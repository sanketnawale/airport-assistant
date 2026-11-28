package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.flight.domain.FlightOccurrenceEntity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Shared view builder for internal API responses and outbox payloads. */
public final class InternalViews {

    private InternalViews() {
    }

    public static Map<String, Object> view(CanonicalFlightOccurrence c, UUID trackingJobId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("occurrenceId", c.identity().stableKey());
        if (trackingJobId != null) {
            out.put("trackingJobId", trackingJobId.toString());
        }
        out.put("tenantId", c.tenantId());
        out.put("providerId", c.identity().providerId());
        out.put("providerFlightId", c.providerFlightId());
        out.put("operatingFlightNumber", c.operating().flightNumber());
        out.put("operatingAirlineIata", c.operating().airlineIata());
        out.put("scheduledDate", c.identity().scheduledDate());
        out.put("direction", c.direction().name());
        out.put("airportIata", c.airportIata());
        out.put("destinationIata", c.destinationIata().valueOrNull());
        out.put("originIata", c.originIata().valueOrNull());
        out.put("status", c.status().name());
        out.put("sourceStatus", c.sourceStatus().valueOrNull());
        out.put("freshness", c.freshness().name());
        out.put("terminal", c.terminal().valueOrNull());
        out.put("gate", c.gate().valueOrNull());
        out.put("baggageBelt", c.baggageBelt().valueOrNull());
        out.put("checkInArea", c.checkInArea().valueOrNull());
        var times = new LinkedHashMap<String, Object>();
        c.times().all().forEach((kind, t) -> {
            var each = new LinkedHashMap<String, Object>();
            each.put("scheduled", t.scheduled().valueOrNull());
            each.put("estimated", t.estimated().valueOrNull());
            each.put("actual", t.actual().valueOrNull());
            times.put(kind.name(), each);
        });
        out.put("times", times);
        out.put("sourceUpdatedAt", c.sourceUpdatedAt().valueOrNull());
        out.put("retrievedAt", c.retrievedAt());
        return out;
    }

    public static Map<String, Object> view(FlightOccurrenceEntity e) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("occurrenceId", e.getId().toString());
        out.put("tenantId", e.getTenantId());
        out.put("providerId", e.getProviderId());
        out.put("providerFlightId", e.getProviderFlightId());
        out.put("operatingFlightNumber", e.getOperatingFlightNo());
        out.put("scheduledDate", e.getScheduledDate().toString());
        out.put("direction", e.getDirection().name());
        out.put("airportIata", e.getAirportIata());
        out.put("originIata", e.getOriginIata());
        out.put("destinationIata", e.getDestinationIata());
        out.put("status", e.getStatus());
        out.put("sourceStatus", e.getSourceStatus());
        out.put("freshness", e.getFreshness().name());
        out.put("terminal", e.getTerminal());
        out.put("gate", e.getGate());
        out.put("sourceUpdatedAt", e.getSourceUpdatedAt());
        out.put("retrievedAt", e.getRetrievedAt());
        return out;
    }
}
