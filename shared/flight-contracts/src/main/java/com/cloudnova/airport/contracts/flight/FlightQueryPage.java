package com.cloudnova.airport.contracts.flight;

import java.util.List;

/** One page of query results. */
public record FlightQueryPage(
        List<NormalisationResult> items,
        String nextCursor,
        boolean hasMore,
        SnapshotType snapshotType) {

    public FlightQueryPage {
        items = items == null ? List.of() : List.copyOf(items);
        hasMore = nextCursor != null && !nextCursor.isBlank();
    }
}
