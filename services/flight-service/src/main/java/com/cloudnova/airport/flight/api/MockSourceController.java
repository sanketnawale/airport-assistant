package com.cloudnova.airport.flight.api;

import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dev-only fake airport sources. Serves the two different provider formats
 * from versioned classpath fixtures so connector polling is end-to-end
 * WITHOUT any real provider call. Never enabled in production profiles.
 */
@RestController
@RequestMapping("/mock")
@Profile("mocksource")
public class MockSourceController {

    private static final Map<String, String> FILES = Map.of(
            "alpha", "fixtures/mock-alpha/flights.json",
            "bravo", "fixtures/mock-bravo/flights.json");

    private final ObjectMapper mapper;
    private final Map<String, String> gateOverrides = new ConcurrentHashMap<>();

    public MockSourceController(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @GetMapping(value = "/{source}/v1/flights", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> flights(@PathVariable String source) {
        return ResponseEntity.ok(render(source));
    }

    /**
     * Single-record endpoint: like a real source, returns only the requested
     * flight (404 when it is not in the window) rather than the whole list.
     */
    @GetMapping(value = "/{source}/v1/flights/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> flight(@PathVariable String source, @PathVariable String id) {
        Map<String, Object> record = findRecord(source, id);
        if (record == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(write(record));
    }

    /**
     * Dev-only test control: move one mock flight's gate without touching a
     * real provider. The normal tracking poller observes the change on its
     * next scheduled pass, so the rest of the pipeline remains unmodified.
     */
    @PostMapping(value = "/{source}/v1/flights/{id}/gate",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> setGate(@PathVariable String source,
                                          @PathVariable String id,
                                          @RequestBody Map<String, String> body) {
        String gate = body.get("gate");
        if (gate == null || gate.isBlank()) {
            return ResponseEntity.badRequest().body("{\"error\":\"gate is required\"}");
        }
        if (findRecord(source, id) == null) {
            return ResponseEntity.notFound().build();
        }
        gateOverrides.put(key(source, id), gate.trim());
        return ResponseEntity.ok("{\"updated\":true}");
    }

    @DeleteMapping("/{source}/v1/flights/{id}/gate")
    public ResponseEntity<Void> resetGate(@PathVariable String source, @PathVariable String id) {
        gateOverrides.remove(key(source, id));
        return ResponseEntity.noContent().build();
    }

    private String render(String source) {
        Map<String, Object> root = read(source);
        records(root).forEach(record -> applyOverride(source, record));
        return write(root);
    }

    private Map<String, Object> findRecord(String source, String id) {
        for (Map<String, Object> record : records(read(source))) {
            if (id.equals(text(record, "id")) || id.equals(text(record, "ref"))) {
                applyOverride(source, record);
                return record;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> records(Map<String, Object> root) {
        Object flights = root.get("flights");
        return flights instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    private void applyOverride(String source, Map<String, Object> record) {
        String id = text(record, "id");
        String gate = id == null ? null : gateOverrides.get(key(source, id));
        if (gate != null) {
            record.put("gate", gate);
            record.put("updated", Instant.now().toString());
        }
    }

    private String key(String source, String id) {
        return source + "/" + id;
    }

    private String text(Map<String, Object> record, String field) {
        Object value = record.get(field);
        return value == null ? null : value.toString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> read(String source) {
        try {
            return mapper.readValue(load(source), Map.class);
        } catch (Exception e) {
            throw new IllegalStateException("Invalid fixture for " + source, e);
        }
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot write mock response", e);
        }
    }

    private String load(String source) {
        String file = FILES.get(source);
        if (file == null) {
            throw new IllegalArgumentException("Unknown mock source " + source);
        }
        try {
            return new String(new ClassPathResource(file).getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Missing fixture " + file, e);
        }
    }
}
