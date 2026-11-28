package com.cloudnova.airport.contracts.flight;

import java.util.List;

/** Outcome of normalising one source record. */
public record NormalisationResult(
        CanonicalFlightOccurrence occurrence,
        SnapshotType snapshotType,
        List<NormalisationIssue> issues) {

    public boolean hasUnknownStatus() {
        return occurrence.status() == FlightStatus.UNKNOWN
                || issues.stream().anyMatch(i -> i.type() == NormalisationIssue.IssueType.UNKNOWN_STATUS);
    }

    public boolean hasBlockingIssues() {
        return issues.stream().anyMatch(i -> i.type() == NormalisationIssue.IssueType.INVALID
                && i.fieldPath().equals("identity"));
    }
}
