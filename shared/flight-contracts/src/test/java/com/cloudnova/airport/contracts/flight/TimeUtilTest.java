package com.cloudnova.airport.contracts.flight;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Local dates, UTC conversion and DST boundaries (acceptance criterion 3).
 * Europe/Amsterdam transitions: 2026-03-29 spring-forward (02:00 CET ->
 * 03:00 CEST), 2026-10-25 fall-back (03:00 CEST -> 02:00 CET).
 */
class TimeUtilTest {

    @Test
    void normalLocalTimeConvertsToUtc() {
        // 2026-11-16T09:35:00 local Amsterdam (CET, UTC+1) -> 08:35Z
        FieldValue<Instant> result = TimeUtil.parseLocalDateTime("2026-11-16T09:35:00", "Europe/Amsterdam");
        assertEquals(FieldValue.State.PRESENT, result.state());
        assertEquals(Instant.parse("2026-11-16T08:35:00Z"), result.valueOrNull());
    }

    @Test
    void summerLocalTimeConvertsToUtc() {
        // 2026-07-01T12:00:00 local Amsterdam (CEST, UTC+2) -> 10:00Z
        FieldValue<Instant> result = TimeUtil.parseLocalDateTime("2026-07-01T12:00:00", "Europe/Amsterdam");
        assertEquals(Instant.parse("2026-07-01T10:00:00Z"), result.valueOrNull());
    }

    @Test
    void missingYieldsMissingNotInvented() {
        assertEquals(FieldValue.State.MISSING,
                TimeUtil.parseLocalDateTime(null, "Europe/Amsterdam").state());
        assertEquals(FieldValue.State.MISSING,
                TimeUtil.parseLocalDateTime("  ", "Europe/Amsterdam").state());
    }

    @Test
    void invalidYieldsInvalidWithReason() {
        FieldValue<Instant> result = TimeUtil.parseLocalDateTime("not-a-date", "Europe/Amsterdam");
        assertEquals(FieldValue.State.INVALID, result.state());
        assertTrue(result.invalidReason().contains("not an ISO local date-time"));
    }

    @Test
    void springForwardGapShiftsForward() {
        // 02:30 does not exist on 2026-03-29 in Amsterdam; java.time resolves
        // it as 03:30 CEST. The behaviour is deterministic and documented.
        FieldValue<Instant> result = TimeUtil.parseLocalDateTime("2026-03-29T02:30:00", "Europe/Amsterdam");
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"), result.valueOrNull());
    }

    @Test
    void fallBackOverlapResolvesToEarlierOffset() {
        // 02:30 occurs twice on 2026-10-25; java.time resolves the earlier
        // offset (CEST +02:00) -> 00:30Z.
        FieldValue<Instant> result = TimeUtil.parseLocalDateTime("2026-10-25T02:30:00", "Europe/Amsterdam");
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), result.valueOrNull());
    }

    @Test
    void transitionDayStartStaysConsistent() {
        // 01:00Z on 2026-03-29 is the exact transition instant.
        FieldValue<Instant> before = TimeUtil.parseLocalDateTime("2026-03-29T01:59:00", "Europe/Amsterdam");
        assertEquals(Instant.parse("2026-03-29T00:59:00Z"), before.valueOrNull());
        FieldValue<Instant> after = TimeUtil.parseLocalDateTime("2026-03-29T03:01:00", "Europe/Amsterdam");
        assertEquals(Instant.parse("2026-03-29T01:01:00Z"), after.valueOrNull());
    }

    @Test
    void localDateUsesAirportZone() {
        // 2026-11-16T23:30:00Z is already 2026-11-17 local in Amsterdam.
        assertEquals("2026-11-17",
                TimeUtil.localDate(Instant.parse("2026-11-16T23:30:00Z"), "Europe/Amsterdam").toString());
        assertEquals("2026-11-16",
                TimeUtil.localDate(Instant.parse("2026-11-16T22:30:00Z"), "Europe/Amsterdam").toString());
    }
}
