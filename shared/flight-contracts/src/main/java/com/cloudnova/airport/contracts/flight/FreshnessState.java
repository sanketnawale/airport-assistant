package com.cloudnova.airport.contracts.flight;

/**
 * Freshness of the stored representation, updated by the polling pipeline.
 * A provider outage or HTTP 429 must never overwrite last-known data;
 * instead freshness degrades to STALE or RETRIEVAL_FAILED.
 */
public enum FreshnessState {
    /** Retrieved within the configured fresh window. */
    CURRENT,
    /** Last retrieval succeeded but is older than the fresh window. */
    STALE,
    /** Latest retrieval attempt failed (timeout, quota, source error). */
    RETRIEVAL_FAILED,
    /** No retrieval has succeeded yet and no attempt has been made. */
    UNKNOWN
}
