package com.cloudnova.airport.contracts.flight;

import java.util.Objects;

/**
 * Distinguishes the four ways a source field can be observed:
 * <ul>
 *   <li>{@link #PRESENT} - a valid value was supplied by the source,</li>
 *   <li>{@link #MISSING} - the field was absent from the payload,</li>
 *   <li>{@link #CLEARED} - the source explicitly nulls/removes a previously
 *       published value,</li>
 *   <li>{@link #INVALID} - the field was present but could not be parsed.</li>
 * </ul>
 * Values are never invented. Only MISSING/INVALID may be populated with
 * fallback values by explicit, documented business decisions, never silently
 * in the normaliser.
 */
public final class FieldValue<T> {

    public enum State { PRESENT, MISSING, CLEARED, INVALID }

    private static final FieldValue<?> MISSING_INSTANCE =
            new FieldValue<>(State.MISSING, null, null);
    private static final FieldValue<?> CLEARED_INSTANCE =
            new FieldValue<>(State.CLEARED, null, null);

    private final State state;
    private final T value;
    private final String invalidReason;

    private FieldValue(State state, T value, String invalidReason) {
        this.state = state;
        this.value = value;
        this.invalidReason = invalidReason;
    }

    @SuppressWarnings("unchecked")
    public static <T> FieldValue<T> present(T value) {
        Objects.requireNonNull(value, "present value must not be null");
        return new FieldValue<>(State.PRESENT, value, null);
    }

    @SuppressWarnings("unchecked")
    public static <T> FieldValue<T> missing() {
        return (FieldValue<T>) MISSING_INSTANCE;
    }

    @SuppressWarnings("unchecked")
    public static <T> FieldValue<T> cleared() {
        return (FieldValue<T>) CLEARED_INSTANCE;
    }

    public static <T> FieldValue<T> invalid(String reason) {
        return new FieldValue<>(State.INVALID, null,
                Objects.requireNonNull(reason, "invalid reason must not be null"));
    }

    public State state() {
        return state;
    }

    /** Returns the value or {@code null} unless state is PRESENT. */
    public T valueOrNull() {
        return state == State.PRESENT ? value : null;
    }

    public T orElse(T fallback) {
        return state == State.PRESENT ? value : fallback;
    }

    public boolean isPresent() {
        return state == State.PRESENT;
    }

    public boolean isCleared() {
        return state == State.CLEARED;
    }

    public boolean isInvalid() {
        return state == State.INVALID;
    }

    public String invalidReason() {
        return invalidReason;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof FieldValue<?> other)) return false;
        return state == other.state
                && Objects.equals(value, other.value)
                && Objects.equals(invalidReason, other.invalidReason);
    }

    @Override
    public int hashCode() {
        return Objects.hash(state, value, invalidReason);
    }

    @Override
    public String toString() {
        return switch (state) {
            case PRESENT -> "present(" + value + ")";
            case MISSING -> "missing";
            case CLEARED -> "cleared";
            case INVALID -> "invalid(" + invalidReason + ")";
        };
    }
}
