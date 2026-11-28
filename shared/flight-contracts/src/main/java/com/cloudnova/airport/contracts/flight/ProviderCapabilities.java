package com.cloudnova.airport.contracts.flight;

/**
 * Explicit provider capabilities. Sources differ; capabilities are declared
 * rather than discovered at runtime.
 */
public record ProviderCapabilities(
        boolean supportsQueryOccurrences,
        boolean supportsGetByProviderFlightId,
        /** Cursor/offset based pagination when listing. */
        boolean paginated,
        /** Source pushes changes to us (webhook); false means we poll. */
        boolean sourcePush,
        /** Raw source status vocabulary is configurable via mapping. */
        boolean configurableStatusMapping,
        /** Provider publishes a source-side update timestamp. */
        boolean publishesSourceUpdateTimestamp,
        /** Minimum interval the source tolerates between polls, seconds. */
        long minimumPollIntervalSeconds,
        /** Fields this source can populate. */
        java.util.Set<String> supportedFields) {

    public ProviderCapabilities {
        supportedFields = supportedFields == null ? java.util.Set.of() : java.util.Set.copyOf(supportedFields);
    }
}
