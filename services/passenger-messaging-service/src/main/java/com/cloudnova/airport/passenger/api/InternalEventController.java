package com.cloudnova.airport.passenger.api;

import com.cloudnova.airport.passenger.service.NotificationIngestService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;

/**
 * Internal endpoint receiving durable flight events from the flight-service.
 * Requires the internal service identity token. Idempotent by eventId.
 */
@RestController
@RequestMapping("/internal")
public class InternalEventController {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final NotificationIngestService ingestService;

    public InternalEventController(NotificationIngestService ingestService) {
        this.ingestService = ingestService;
    }

    public record FlightEventRequest(String eventId, String eventType, String tenantId, String payload) {
    }

    @PostMapping("/flight-events")
    public ResponseEntity<Map<String, Object>> ingest(@org.springframework.validation.annotation.Validated
                                                      @org.springframework.web.bind.annotation.RequestBody
                                                      FlightEventRequest request) {
        if (request.eventId() == null || request.eventId().isBlank()
                || request.tenantId() == null || request.tenantId().isBlank()
                || request.payload() == null || request.payload().isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "eventId, tenantId and payload are required");
        }
        UUID eventId;
        try {
            eventId = UUID.fromString(request.eventId());
        } catch (IllegalArgumentException e) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "eventId must be a UUID");
        }
        JsonNode payload = JSON.readTree(request.payload());
        NotificationIngestService.IngestResult result = ingestService.ingest(eventId, request.tenantId(), payload);
        // 200 for both new and duplicate events: the sender treats duplicates as
        // delivered. Quarantined events are explicitly marked as not routed.
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("accepted", true);
        body.put("duplicate", !result.newEvent());
        if (result.newEvent()) {
            body.put("routed", result.routed());
            body.put("quarantined", result.quarantined());
            body.put("deliveryTasks", result.deliveryTasks());
        }
        return ResponseEntity.ok(body);
    }
}
