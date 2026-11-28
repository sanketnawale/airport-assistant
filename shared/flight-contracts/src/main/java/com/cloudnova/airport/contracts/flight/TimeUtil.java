package com.cloudnova.airport.contracts.flight;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;

/**
 * Timezone handling primitives for connectors. Local timestamps are always
 * interpreted in the airport timezone and converted to UTC instants.
 * Parsing failures yield FieldValue.invalid rather than fallback guesses.
 */
public final class TimeUtil {

    private TimeUtil() {
    }

    public static FieldValue<Instant> parseLocalDateTime(String raw, String timezoneId) {
        if (raw == null || raw.isBlank()) {
            return FieldValue.missing();
        }
        try {
            LocalDateTime local = LocalDateTime.parse(raw);
            ZonedDateTime zoned = local.atZone(ZoneId.of(timezoneId));
            return FieldValue.present(zoned.toInstant());
        } catch (DateTimeParseException e) {
            return FieldValue.invalid("not an ISO local date-time: " + raw);
        }
    }

    public static FieldValue<Instant> parseInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            return FieldValue.missing();
        }
        try {
            return FieldValue.present(Instant.parse(raw));
        } catch (DateTimeParseException e) {
            return FieldValue.invalid("not an ISO instant: " + raw);
        }
    }

    /** Local date (airport tz) of an instant - used to key occurrences per day. */
    public static LocalDate localDate(Instant instant, String timezoneId) {
        return instant.atZone(ZoneId.of(timezoneId)).toLocalDate();
    }
}
