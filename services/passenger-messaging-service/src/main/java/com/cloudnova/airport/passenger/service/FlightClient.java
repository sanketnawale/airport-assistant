package com.cloudnova.airport.passenger.service;

import com.cloudnova.airport.passenger.config.AppProperties;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

/**
 * Client for the flight-service internal API. Authenticated with the
 * per-environment internal service token; never exposes passenger data.
 */
@Component
public class FlightClient {

    private final AppProperties properties;
    private final RestClient rest;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public FlightClient(AppProperties properties) {
        this.properties = properties;
        this.rest = RestClient.builder().build();
    }

    public record SubscribeResponse(String occurrenceId, String trackingJobId, Map<String, Object> snapshot) {
    }

    /**
     * Registers a (shared) tracking interest and returns the initial
     * current-status snapshot for the occurrence.
     */
    /** Read-only search used to render the flight card before confirmation. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> search(String tenantId, String providerId,
                                            String operatingFlightNumber, String scheduledDate,
                                            String direction) {
        String url = properties.getFlightServiceBaseUrl() + "/internal/flights/search";
        Map<String, Object> request = new java.util.LinkedHashMap<>();
        request.put("tenantId", tenantId);
        request.put("providerId", providerId);
        request.put("operatingFlightNumber", operatingFlightNumber);
        request.put("scheduledDate", scheduledDate);
        if (direction != null && !direction.isBlank()) {
            request.put("direction", direction);
        }
        String body = rest.post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON)
                .header(com.cloudnova.airport.contracts.platform.InternalAuth.HEADER,
                        properties.getInternalToken())
                .body(request)
                .retrieve()
                .body(String.class);
        return mapper.readValue(body, List.class);
    }

    @SuppressWarnings("unchecked")
    public RouteSearchResponse routeSearch(String tenantId, String providerId, String scheduledDate,
                                           String direction, String originIata, String destinationIata,
                                           String timeWindow, String cursor, int limit) {
        String url = properties.getFlightServiceBaseUrl() + "/internal/flights/route-search";
        Map<String, Object> request = new java.util.LinkedHashMap<>();
        request.put("tenantId", tenantId);
        request.put("providerId", providerId);
        request.put("scheduledDate", scheduledDate);
        request.put("direction", direction);
        request.put("originIata", originIata);
        request.put("destinationIata", destinationIata);
        if (timeWindow != null && !timeWindow.isBlank()) {
            request.put("timeWindow", timeWindow);
        }
        if (cursor != null && !cursor.isBlank()) {
            request.put("cursor", cursor);
        }
        request.put("limit", limit);
        String body = rest.post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON)
                .header(com.cloudnova.airport.contracts.platform.InternalAuth.HEADER,
                        properties.getInternalToken())
                .body(request)
                .retrieve()
                .body(String.class);
        Map<String, Object> payload = mapper.readValue(body, Map.class);
        List<Map<String, Object>> items = (List<Map<String, Object>>) payload.get("items");
        String nextCursor = payload.get("nextCursor") == null
                ? null : String.valueOf(payload.get("nextCursor"));
        boolean truncated = Boolean.TRUE.equals(payload.get("truncated"));
        return new RouteSearchResponse(items == null ? List.of() : items,
                nextCursor == null || nextCursor.isBlank() ? null : nextCursor, truncated);
    }

    public record RouteSearchResponse(List<Map<String, Object>> items, String nextCursor,
                                      boolean truncated) {
    }

    @SuppressWarnings("unchecked")
    public SubscribeResponse subscribe(String tenantId, String providerId, String operatingFlightNumber,
                                       String scheduledDate, String direction) {
        String url = properties.getFlightServiceBaseUrl() + "/internal/subscriptions";
        String body = rest.post()
                .uri(url)
                .contentType(MediaType.APPLICATION_JSON)
                .header(com.cloudnova.airport.contracts.platform.InternalAuth.HEADER,
                        properties.getInternalToken())
                .body(Map.of(
                        "tenantId", tenantId,
                        "providerId", providerId,
                        "operatingFlightNumber", operatingFlightNumber,
                        "scheduledDate", scheduledDate,
                        "direction", direction))
                .retrieve()
                .body(String.class);
        Map<String, Object> payload = mapper.readValue(body, Map.class);
        String snapshotJson = String.valueOf(payload.get("snapshot"));
        Map<String, Object> snapshot = mapper.readValue(snapshotJson, Map.class);
        return new SubscribeResponse(
                String.valueOf(payload.get("occurrenceId")),
                String.valueOf(payload.get("trackingJobId")),
                snapshot);
    }
}
