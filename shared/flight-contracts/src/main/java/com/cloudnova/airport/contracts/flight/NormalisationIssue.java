package com.cloudnova.airport.contracts.flight;

/** Issues found while normalising a source payload. */
public record NormalisationIssue(
        String fieldPath,
        IssueType type,
        String detail) {

    public enum IssueType {
        /** Field absent from the payload. */
        MISSING,
        /** Field present but unparsable/invalid. */
        INVALID,
        /** Source status present but not covered by the status mapping. */
        UNKNOWN_STATUS,
        /** Source publishes a field the canonical model has no slot for. */
        UNSUPPORTED_FIELD
    }
}
