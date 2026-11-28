package com.cloudnova.airport.contracts.flight;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Provider-independent representation of one operating flight occurrence.
 *
 * <p>Field rules:
 * <ul>
 *   <li>Fields the source does not publish are MISSING - never invented,</li>
 *   <li>{@code sourceStatus} is the raw status exactly as received,</li>
 *   <li>{@code status} is the canonical mapping; UNKNOWN when the source
 *       status has no configured mapping,</li>
 *   <li>{@code sourceUpdatedAt} is source-provided change time (MISSING if
 *       the source has none),</li>
 *   <li>{@code retrievedAt} is always set by the connector infrastructure.</li>
 * </ul>
 */
public record CanonicalFlightOccurrence(
        String tenantId,
        OccurrenceIdentity identity,
        String providerFlightId,
        Airline operating,
        List<Airline> marketingCodeshares,
        FlightDirection direction,
        String airportIata,
        String airportIcao,
        FieldValue<String> originIata,
        FieldValue<String> destinationIata,
        FieldValue<String> originIcao,
        FieldValue<String> destinationIcao,
        String airportTimezone,
        EventTimestamps times,
        FieldValue<String> terminal,
        FieldValue<String> gate,
        FieldValue<String> checkInArea,
        FieldValue<String> baggageBelt,
        FlightStatus status,
        FieldValue<String> sourceStatus,
        FieldValue<Instant> sourceUpdatedAt,
        Instant retrievedAt,
        FreshnessState freshness) {

    public CanonicalFlightOccurrence {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (operating == null || operating.flightNumber() == null || operating.flightNumber().isBlank()) {
            throw new IllegalArgumentException("operating flight number is required");
        }
        if (direction == null) {
            throw new IllegalArgumentException("direction is required");
        }
        if (airportIata == null || !airportIata.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("airportIata must be a 3-letter IATA code");
        }
        if (airportTimezone == null || airportTimezone.isBlank()) {
            throw new IllegalArgumentException("airportTimezone is required");
        }
        java.time.ZoneId.of(airportTimezone); // validate IANA id
        if (times == null) {
            times = new EventTimestamps();
        }
        if (retrievedAt == null) {
            throw new IllegalArgumentException("retrievedAt is required");
        }
        if (status == null) {
            throw new IllegalArgumentException("status is required");
        }
        if (freshness == null) {
            freshness = FreshnessState.UNKNOWN;
        }
        marketingCodeshares = marketingCodeshares == null ? List.of() : List.copyOf(marketingCodeshares);
    }

    /** Operating airline + flight number, e.g. airline "KL" and number "1234". */
    public record Airline(String airlineIata, String airlineIcao, String flightNumber) {
    }

    public Optional<Instant> primaryScheduledTime() {
        FlightEventKind kind = direction == FlightDirection.ARRIVAL
                ? FlightEventKind.LANDING
                : FlightEventKind.OFFBLOCK;
        return times.get(kind)
                .map(t -> t.scheduled().valueOrNull())
                .flatMap(i -> Optional.ofNullable(i));
    }
}
