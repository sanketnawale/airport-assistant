package com.cloudnova.airport.contracts.flight;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * Scheduled/estimated/actual timestamps per explicit event kind.
 * A kind that the source does not publish at all is simply absent from the
 * map; a kind the source publishes as null is CLEARED; an unparsable value is
 * INVALID.
 */
public final class EventTimestamps {

    /** A value must never be null; use FieldValue to express absence. */
    public record EventTime(
            FieldValue<Instant> scheduled,
            FieldValue<Instant> estimated,
            FieldValue<Instant> actual) {
    }

    private final Map<FlightEventKind, EventTime> times = new EnumMap<>(FlightEventKind.class);

    public EventTimestamps() {
    }

    public EventTimestamps put(FlightEventKind kind, EventTime time) {
        times.put(kind, time);
        return this;
    }

    public Optional<EventTime> get(FlightEventKind kind) {
        return Optional.ofNullable(times.get(kind));
    }

    public EventTime orEmpty(FlightEventKind kind) {
        return times.getOrDefault(kind,
                new EventTime(FieldValue.missing(), FieldValue.missing(), FieldValue.missing()));
    }

    public Map<FlightEventKind, EventTime> all() {
        return Map.copyOf(times);
    }

    public boolean isEmpty() {
        return times.isEmpty();
    }
}
