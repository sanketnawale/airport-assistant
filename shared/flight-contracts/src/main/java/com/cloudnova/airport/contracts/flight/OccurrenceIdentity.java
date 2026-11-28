package com.cloudnova.airport.contracts.flight;

/** Components that uniquely identify one operating flight occurrence across providers. */
public record OccurrenceIdentity(
        String tenantId,
        String providerId,
        String operatingFlightNumber,
        String scheduledDate,
        String airportIata) {

    public OccurrenceIdentity {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (providerId == null || providerId.isBlank()) {
            throw new IllegalArgumentException("providerId is required");
        }
        if (operatingFlightNumber == null || operatingFlightNumber.isBlank()) {
            throw new IllegalArgumentException("operatingFlightNumber is required");
        }
        if (scheduledDate == null || !scheduledDate.matches("\\d{4}-\\d{2}-\\d{2}")) {
            throw new IllegalArgumentException("scheduledDate must be ISO-8601 yyyy-MM-dd");
        }
        if (airportIata == null || !airportIata.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("airportIata must be a 3-letter IATA code");
        }
    }

    public String stableKey() {
        return tenantId + ":" + providerId + ":" + operatingFlightNumber + ":"
                + scheduledDate + ":" + airportIata + ":" + "occurrence";
    }
}
