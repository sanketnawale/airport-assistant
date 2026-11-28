package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.EventTimestamps;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightEventKind;
import com.cloudnova.airport.contracts.flight.FlightStatus;
import com.cloudnova.airport.contracts.flight.FieldValue;
import com.cloudnova.airport.contracts.flight.FreshnessState;
import com.cloudnova.airport.contracts.flight.OccurrenceIdentity;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import com.cloudnova.airport.contracts.flight.SnapshotType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence.Airline;

class ChangeAndMergeTest {

    private CanonicalFlightOccurrence occurrence(String flightNo, FlightStatus status, String gate,
                                                 Instant offblockScheduled, Instant offblockEstimated) {
        EventTimestamps times = new EventTimestamps();
        if (offblockScheduled != null || offblockEstimated != null) {
            times.put(FlightEventKind.OFFBLOCK, new EventTimestamps.EventTime(
                    offblockScheduled == null ? FieldValue.missing() : FieldValue.present(offblockScheduled),
                    offblockEstimated == null ? FieldValue.missing() : FieldValue.present(offblockEstimated),
                    FieldValue.missing()));
        }
        return new CanonicalFlightOccurrence(
                "tenant", identity(flightNo), "pid-" + flightNo,
                new Airline("KL", "KLM", flightNo), List.of(),
                FlightDirection.DEPARTURE, "AMS", "EHAM",
                FieldValue.missing(), FieldValue.present("BCN"),
                FieldValue.missing(), FieldValue.present("LEBL"),
                "Europe/Amsterdam", times,
                FieldValue.missing(), gate == null ? FieldValue.missing() : FieldValue.present(gate),
                FieldValue.missing(), FieldValue.missing(),
                status, FieldValue.present(status.name()),
                FieldValue.present(Instant.parse("2026-11-14T09:00:00Z")),
                Instant.parse("2026-11-14T09:00:00Z"),
                FreshnessState.CURRENT);
    }

    private OccurrenceIdentity identity(String flightNo) {
        return new OccurrenceIdentity("tenant", "mock-alpha", flightNo, "2026-11-16", "AMS");
    }

    @Test
    void metadataOnlyChangeIsNotMeaningful() {
        CanonicalFlightOccurrence old = occurrence("KL1234", FlightStatus.SCHEDULED, "D12",
                Instant.parse("2026-11-16T08:35:00Z"), Instant.parse("2026-11-16T08:41:00Z"));
        CanonicalFlightOccurrence same = occurrence("KL1234", FlightStatus.SCHEDULED, "D12",
                Instant.parse("2026-11-16T08:35:00Z"), Instant.parse("2026-11-16T08:41:00Z"));
        var later = new CanonicalFlightOccurrence(
                same.tenantId(), same.identity(), same.providerFlightId(), same.operating(),
                same.marketingCodeshares(), same.direction(), same.airportIata(), same.airportIcao(),
                same.originIata(), same.destinationIata(), same.originIcao(), same.destinationIcao(),
                same.airportTimezone(), same.times(), same.terminal(), same.gate(), same.checkInArea(),
                same.baggageBelt(), same.status(), same.sourceStatus(),
                FieldValue.present(Instant.parse("2026-11-14T10:00:00Z")),
                Instant.parse("2026-11-14T10:00:00Z"), FreshnessState.STALE);
        List<String> changes = new ChangeDetector().diff(old, later);
        assertTrue(changes.isEmpty(), "sourceUpdatedAt/retrievedAt/freshness alone are not meaningful");
    }

    @Test
    void statusAndGateChangesAreMeaningful() {
        var detector = new ChangeDetector();
        CanonicalFlightOccurrence old = occurrence("KL1234", FlightStatus.SCHEDULED, "D12",
                Instant.parse("2026-11-16T08:35:00Z"), Instant.parse("2026-11-16T08:41:00Z"));
        CanonicalFlightOccurrence updated = occurrence("KL1234", FlightStatus.DELAYED, "D14",
                Instant.parse("2026-11-16T08:50:00Z"), Instant.parse("2026-11-16T08:56:00Z"));
        List<String> changes = detector.diff(old, updated);
        assertTrue(changes.contains("status"));
        assertTrue(changes.contains("gate"));
        assertTrue(changes.contains("times.OFFBLOCK.scheduled"));
        assertTrue(changes.contains("times.OFFBLOCK.estimated"));
    }

    @Test
    void fullSnapshotClearsAbsentFields() {
        var detector = new ChangeDetector();
        CanonicalFlightOccurrence old = occurrence("KL1234", FlightStatus.SCHEDULED, "D12",
                Instant.parse("2026-11-16T08:35:00Z"), Instant.parse("2026-11-16T08:41:00Z"));
        CanonicalFlightOccurrence incoming = occurrence("KL1234", FlightStatus.SCHEDULED, null,
                Instant.parse("2026-11-16T08:35:00Z"), Instant.parse("2026-11-16T08:41:00Z"));
        var merged = OccurrenceService.merge(old, incoming, SnapshotType.FULL);
        assertEquals(FieldValue.State.MISSING, merged.gate().state());
        assertTrue(detector.diff(old, merged).contains("gate"));
    }

    @Test
    void partialSnapshotKeepsAbsentFields() {
        CanonicalFlightOccurrence old = occurrence("KL1234", FlightStatus.SCHEDULED, "D12",
                Instant.parse("2026-11-16T08:35:00Z"), Instant.parse("2026-11-16T08:41:00Z"));
        CanonicalFlightOccurrence incoming = occurrence("KL1234", FlightStatus.BOARDING, null,
                Instant.parse("2026-11-16T08:35:00Z"), Instant.parse("2026-11-16T08:41:00Z"));
        var merged = OccurrenceService.merge(old, incoming, SnapshotType.PARTIAL);
        assertEquals(FieldValue.State.PRESENT, merged.gate().state());
        assertEquals("D12", merged.gate().valueOrNull());
        assertEquals(FlightStatus.BOARDING, merged.status());
    }

    @Test
    void invalidFieldNeverErasesKnownGoodData() {
        CanonicalFlightOccurrence old = occurrence("KL1234", FlightStatus.SCHEDULED, "D12",
                Instant.parse("2026-11-16T08:35:00Z"), Instant.parse("2026-11-16T08:41:00Z"));
        CanonicalFlightOccurrence broken = occurrence("KL1234", FlightStatus.UNKNOWN, "D12",
                Instant.parse("2026-11-16T08:35:00Z"), Instant.parse("2026-11-16T08:41:00Z"));
        var withBrokenStatus = new CanonicalFlightOccurrence(
                broken.tenantId(), broken.identity(), broken.providerFlightId(), broken.operating(),
                broken.marketingCodeshares(), broken.direction(), broken.airportIata(), broken.airportIcao(),
                broken.originIata(), broken.destinationIata(), broken.originIcao(), broken.destinationIcao(),
                broken.airportTimezone(), broken.times(), broken.terminal(), broken.gate(), broken.checkInArea(),
                broken.baggageBelt(), FlightStatus.UNKNOWN, FieldValue.invalid("unparsable"),
                broken.sourceUpdatedAt(), broken.retrievedAt(), FreshnessState.CURRENT);
        var merged = OccurrenceService.merge(old, withBrokenStatus, SnapshotType.PARTIAL);
        assertEquals(FlightStatus.SCHEDULED, merged.status(), "invalid status keeps last-known status");
        assertEquals(FieldValue.State.PRESENT, merged.sourceStatus().state(),
                "invalid source status keeps last-known source status");
    }

    @Test
    void firstSnapshotHasNoChangeEvents() {
        var detector = new ChangeDetector();
        CanonicalFlightOccurrence first = occurrence("KL1234", FlightStatus.SCHEDULED, "D12",
                Instant.parse("2026-11-16T08:35:00Z"), Instant.parse("2026-11-16T08:41:00Z"));
        assertTrue(detector.diff(null, first).isEmpty());
    }
}
