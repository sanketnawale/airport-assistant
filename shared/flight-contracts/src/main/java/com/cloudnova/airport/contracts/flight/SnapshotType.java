package com.cloudnova.airport.contracts.flight;

/** How the source described the payload: complete snapshot or partial delta. */
public enum SnapshotType {
    /** Full record: fields absent from the payload mean the source has no value. */
    FULL,
    /** Partial update: only present/cleared fields change previously known values. */
    PARTIAL
}
