package com.cloudnova.airport.contracts.flight;

/**
 * Explicit timestamp event kinds. Landing time, gate-arrival time, boarding
 * time, off-block time and takeoff time are deliberately distinct events and
 * must never be collapsed into one ambiguous timestamp.
 */
public enum FlightEventKind {
    /** Check-in desks open (local airport event). */
    CHECKIN_OPEN("check-in opens"),
    /** Boarding at the gate starts. */
    BOARDING_START("boarding starts"),
    /** Aircraft pushes back / off-block. */
    OFFBLOCK("aircraft off-block"),
    /** Wheels up / takeoff. */
    TAKEOFF("takeoff"),
    /** Wheels down / landing. */
    LANDING("landing"),
    /** Aircraft arrives at the gate / on-blocks. */
    GATE_ARRIVAL("gate arrival"),
    /** First baggage belt availability for the flight. */
    BAGGAGE_READY("baggage available");

    private final String meaning;

    FlightEventKind(String meaning) {
        this.meaning = meaning;
    }

    public String meaning() {
        return meaning;
    }
}
