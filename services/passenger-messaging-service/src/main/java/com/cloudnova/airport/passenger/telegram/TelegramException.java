package com.cloudnova.airport.passenger.telegram;

import java.time.Duration;

/**
 * Typed Telegram failure. Messages never contain the bot token or a
 * token-bearing URL; the HTTP client catches low-level exceptions before they
 * can reach logs.
 */
public class TelegramException extends RuntimeException {

    public enum Kind { BLOCKED, RATE_LIMITED, RETRYABLE, PERMANENT }

    private final Kind kind;
    private final Duration retryAfter;
    private final int status;

    public TelegramException(Kind kind, int status, Duration retryAfter, String safeMessage) {
        super(safeMessage);
        this.kind = kind;
        this.status = status;
        this.retryAfter = retryAfter == null ? Duration.ZERO : retryAfter;
    }

    public Kind kind() {
        return kind;
    }

    public Duration retryAfter() {
        return retryAfter;
    }

    public int status() {
        return status;
    }
}
