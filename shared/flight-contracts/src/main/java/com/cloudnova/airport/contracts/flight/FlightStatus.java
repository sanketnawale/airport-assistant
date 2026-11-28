package com.cloudnova.airport.contracts.flight;

/**
 * Canonical operational status, independent of any airport source vocabulary.
 *
 * <p>UNKNOWN is used when the source status is present but has no configured
 * mapping. It is never conflated with a missing status field, which is simply
 * absent.</p>
 */
public enum FlightStatus {
    SCHEDULED,
    DELAYED,
    BOARDING,
    GATE_CLOSED,
    DEPARTED,
    EN_ROUTE,
    LANDED,
    ARRIVED,
    CANCELLED,
    DIVERTED,
    UNKNOWN
}
