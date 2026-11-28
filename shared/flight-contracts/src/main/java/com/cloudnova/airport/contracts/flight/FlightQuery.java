package com.cloudnova.airport.contracts.flight;

/**
 * Query window for occurrence listing. Dates/times are expressed in the
 * airport timezone; the connector converts as needed.
 *
 * <p>{@code operatingFlightNumber} is an optional server-side narrowing hint.
 * It lets a connector avoid downloading a whole day of flights when the
 * caller already knows which operating flight it needs. Connectors may ignore
 * it; callers must still filter the returned records.</p>
 */
public record FlightQuery(
        String tenantId,
        FlightDirection direction,
        String localDate,
        Integer limit,
        String cursor,
        String operatingFlightNumber,
        String originIata,
        String destinationIata) {

    public FlightQuery {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (direction == null) {
            throw new IllegalArgumentException("direction is required");
        }
        if (localDate == null || !localDate.matches("\\d{4}-\\d{2}-\\d{2}")) {
            throw new IllegalArgumentException("localDate must be ISO-8601 yyyy-MM-dd");
        }
        if (originIata != null && !originIata.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("originIata must be a 3-letter IATA code");
        }
        if (destinationIata != null && !destinationIata.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("destinationIata must be a 3-letter IATA code");
        }
    }

    /** Query without a single-flight hint or route filter (existing call sites). */
    public FlightQuery(String tenantId, FlightDirection direction, String localDate,
                       Integer limit, String cursor) {
        this(tenantId, direction, localDate, limit, cursor, null, null, null);
    }

    /** Query with a single-flight hint but no route filter. */
    public FlightQuery(String tenantId, FlightDirection direction, String localDate,
                       Integer limit, String cursor, String operatingFlightNumber) {
        this(tenantId, direction, localDate, limit, cursor, operatingFlightNumber, null, null);
    }
}
