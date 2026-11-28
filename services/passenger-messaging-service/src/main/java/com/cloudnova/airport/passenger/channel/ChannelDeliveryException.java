package com.cloudnova.airport.passenger.channel;

import java.time.Duration;

/** Safe, typed delivery failure from a channel adapter. */
public class ChannelDeliveryException extends RuntimeException {

    public enum Kind { BLOCKED, RATE_LIMITED, RETRYABLE, PERMANENT }

    private final Kind kind;
    private final Duration retryAfter;

    public ChannelDeliveryException(Kind kind, Duration retryAfter, String safeMessage) {
        super(safeMessage);
        this.kind = kind;
        this.retryAfter = retryAfter == null ? Duration.ZERO : retryAfter;
    }

    public Kind kind() {
        return kind;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
