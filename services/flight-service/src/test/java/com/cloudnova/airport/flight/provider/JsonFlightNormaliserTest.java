package com.cloudnova.airport.flight.provider;

import com.cloudnova.airport.contracts.flight.AirportFlightProvider;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightEventKind;
import com.cloudnova.airport.contracts.flight.FlightStatus;
import com.cloudnova.airport.contracts.flight.FieldValue;
import com.cloudnova.airport.contracts.flight.MappingSpec;
import com.cloudnova.airport.contracts.flight.NormalisationIssue;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Acceptance criteria 1 and 2: two different provider formats produce
 * equivalent canonical results; unknown statuses and missing/invalid dates
 * are handled safely.
 */
class JsonFlightNormaliserTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** mock-alpha style mapping: local timestamps, full-word direction, status codes SCH/ENR/... */
    private MappingSpec alphaSpec() {
        return MappingSpec.builder("mock-alpha", "test-tenant", "AMS", "http://localhost:9999", "Europe/Amsterdam")
                .trustedHosts("localhost")
                .airportIcao("EHAM")
                .directionTokens("DEPARTURE", "ARRIVAL")
                .partialUpdates(false)
                .alias("providerFlightId", "id")
                .alias("operatingFlightNumber", "flightno")
                .alias("operatingAirlineIata", "airlineIata")
                .alias("operatingAirlineIcao", "airlineIcao")
                .alias("direction", "dir")
                .alias("sourceStatus", "status")
                .alias("sourceUpdatedAt", "updated")
                .alias("terminal", "terminal")
                .alias("gate", "gate")
                .alias("checkInArea", "checkin")
                .alias("baggageBelt", "belt")
                .alias("destinationIata", "dest")
                .alias("destinationIcao", "destIcao")
                .alias("originIata", "origin")
                .alias("originIcao", "originIcao")
                .alias("event.OFFBLOCK.scheduled", "std")
                .alias("event.OFFBLOCK.estimated", "etd")
                .alias("event.OFFBLOCK.actual", "atd")
                .alias("event.LANDING.scheduled", "sta")
                .alias("event.LANDING.estimated", "eta")
                .alias("event.LANDING.actual", "ata")
                .alias("event.GATE_ARRIVAL.estimated", "gatearrival")
                .status("SCH", FlightStatus.SCHEDULED)
                .status("ENR", FlightStatus.EN_ROUTE)
                .status("BRD", FlightStatus.BOARDING)
                .status("CAN", FlightStatus.CANCELLED)
                .build();
    }

    /** mock-bravo style mapping: nested objects, epoch millis UTC, Dutch statuses, carrier.iata+num. */
    private MappingSpec bravoSpec() {
        return MappingSpec.builder("mock-bravo", "test-tenant", "AMS", "http://localhost:9999", "Europe/Amsterdam")
                .trustedHosts("localhost")
                .airportIcao("EHAM")
                .directionTokens("DEP", "ARR")
                .partialUpdates(false)
                .alias("providerFlightId", "ref")
                .alias("operatingFlightNumber", "carrier.iata+num")
                .alias("operatingAirlineIata", "carrier.iata")
                .alias("operatingAirlineIcao", "carrier.icao")
                .alias("direction", "movement")
                .alias("sourceStatus", "st")
                .alias("sourceUpdatedAt", "srcmod")
                .alias("terminal", "trm")
                .alias("gate", "pos")
                .alias("checkInArea", "ckn")
                .alias("baggageBelt", "belt")
                .alias("destinationIata", "to.iata")
                .alias("destinationIcao", "to.icao")
                .alias("originIata", "from.iata")
                .alias("originIcao", "from.icao")
                .alias("event.OFFBLOCK.scheduled", "sched_ms")
                .alias("event.OFFBLOCK.estimated", "est_ms")
                .alias("event.OFFBLOCK.actual", "act_ms")
                .alias("event.LANDING.scheduled", "sched_ms")
                .alias("event.LANDING.estimated", "est_ms")
                .alias("event.LANDING.actual", "act_ms")
                .alias("event.GATE_ARRIVAL.estimated", "gate_ms")
                .status("GEPLAND", FlightStatus.SCHEDULED)
                .status("ONDERWEG", FlightStatus.EN_ROUTE)
                .status("GEANNULEERD", FlightStatus.CANCELLED)
                .build();
    }

    private List<JsonNode> records(String fixture, String arrayKey) {
        try (var in = java.util.Objects.requireNonNull(
                getClass().getResourceAsStream("/fixtures/" + fixture))) {
            JsonNode root = JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            JsonNode array = root.path(arrayKey);
            if (!array.isArray()) {
                throw new IllegalStateException("Fixture has no array " + arrayKey);
            }
            List<JsonNode> out = new java.util.ArrayList<>();
            for (JsonNode record : array) {
                out.add(record);
            }
            return out;
        } catch (IOException e) {
            throw new IllegalStateException("Missing fixture " + fixture, e);
        }
    }

    @Test
    void twoFormatsProduceEquivalentCanonicalResults() {
        JsonFlightNormaliser alpha = new JsonFlightNormaliser(alphaSpec());
        JsonFlightNormaliser bravo = new JsonFlightNormaliser(bravoSpec());
        Instant retrieved = Instant.parse("2026-11-14T10:10:00Z");

        com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence a = null;
        for (JsonNode record : records("mock-alpha/flights.json", "flights")) {
            NormalisationResult r = alpha.normalise(record, retrieved);
            if (r.occurrence() != null && "KL1234".equals(r.occurrence().operating().flightNumber())) {
                a = r.occurrence();
            }
        }
        com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence b = null;
        for (JsonNode record : records("mock-bravo/flights.json", "movements")) {
            NormalisationResult r = bravo.normalise(record, retrieved);
            if (r.occurrence() != null && "KL1234".equals(r.occurrence().operating().flightNumber())) {
                b = r.occurrence();
            }
        }

        assertNotNull(a);
        assertNotNull(b);
        assertEquals(a.identity().tenantId(), b.identity().tenantId());
        assertEquals(a.identity().operatingFlightNumber(), b.identity().operatingFlightNumber());
        assertEquals(a.identity().scheduledDate(), b.identity().scheduledDate());
        assertEquals(a.identity().airportIata(), b.identity().airportIata());
        assertEquals(a.direction(), b.direction());
        assertEquals(a.status(), b.status(), "SCH and GEPLAND must both map to SCHEDULED");
        assertEquals(a.airportIata(), b.airportIata());
        assertEquals(a.destinationIata().valueOrNull(), b.destinationIata().valueOrNull());
        assertEquals(a.destinationIcao().valueOrNull(), b.destinationIcao().valueOrNull());
        assertEquals(a.terminal().valueOrNull(), b.terminal().valueOrNull());
        assertEquals(a.gate().valueOrNull(), b.gate().valueOrNull());
        assertEquals(a.checkInArea().valueOrNull(), b.checkInArea().valueOrNull());
        assertEquals(a.operating().airlineIata(), b.operating().airlineIata());
        assertEquals(a.operating().airlineIcao(), b.operating().airlineIcao());
        assertEquals(a.sourceUpdatedAt().valueOrNull(), b.sourceUpdatedAt().valueOrNull(),
                "local timestamp and epoch seconds must normalise to the same instant");
        assertEquals(a.times().get(FlightEventKind.OFFBLOCK).orElseThrow().scheduled().valueOrNull(),
                b.times().get(FlightEventKind.OFFBLOCK).orElseThrow().scheduled().valueOrNull());
        assertEquals(a.times().get(FlightEventKind.OFFBLOCK).orElseThrow().estimated().valueOrNull(),
                b.times().get(FlightEventKind.OFFBLOCK).orElseThrow().estimated().valueOrNull());
        // both sources explicitly clear the actual off-block time
        assertEquals(FieldValue.State.CLEARED,
                a.times().get(FlightEventKind.OFFBLOCK).orElseThrow().actual().state());
        assertEquals(FieldValue.State.CLEARED,
                b.times().get(FlightEventKind.OFFBLOCK).orElseThrow().actual().state());
    }

    @Test
    void unknownStatusStaysUnknownAndIsReported() {
        JsonFlightNormaliser alpha = new JsonFlightNormaliser(alphaSpec());
        Instant retrieved = Instant.now();
        boolean found = false;
        for (JsonNode record : records("mock-alpha/flights.json", "flights")) {
            NormalisationResult r = alpha.normalise(record, retrieved);
            if (r.occurrence() != null && "U24098".equals(r.occurrence().operating().flightNumber())) {
                found = true;
                assertEquals(FlightStatus.UNKNOWN, r.occurrence().status());
                assertTrue(r.hasUnknownStatus());
                assertTrue(r.issues().stream().anyMatch(i ->
                        i.type() == NormalisationIssue.IssueType.UNKNOWN_STATUS));
                assertEquals("ZZZ", r.occurrence().sourceStatus().valueOrNull());
            }
        }
        assertTrue(found);
    }

    @Test
    void invalidDateYieldsIssueAndSkippedRecord() {
        JsonFlightNormaliser alpha = new JsonFlightNormaliser(alphaSpec());
        boolean found = false;
        for (JsonNode record : records("mock-alpha/flights.json", "flights")) {
            NormalisationResult r = alpha.normalise(record, Instant.now());
            if (r.occurrence() == null) {
                found = true;
                assertTrue(r.issues().stream().anyMatch(i ->
                        i.type() == NormalisationIssue.IssueType.INVALID));
            }
        }
        assertTrue(found, "the fixture's broken record must be reported, not silently dropped");
    }

    @Test
    void missingFieldsStayMissing() {
        JsonFlightNormaliser alpha = new JsonFlightNormaliser(alphaSpec());
        com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence arrival = null;
        for (JsonNode record : records("mock-alpha/flights.json", "flights")) {
            NormalisationResult r = alpha.normalise(record, Instant.now());
            if (r.occurrence() != null && "KL1235".equals(r.occurrence().operating().flightNumber())) {
                arrival = r.occurrence();
            }
        }
        assertNotNull(arrival);
        assertEquals(FieldValue.State.MISSING, arrival.gate().state());
        assertNull(arrival.gate().valueOrNull());
        assertEquals("4", arrival.baggageBelt().valueOrNull());
        assertEquals(FlightDirection.ARRIVAL, arrival.direction());
        // gate arrival estimate present and distinct from landing estimate
        assertTrue(arrival.times().get(FlightEventKind.GATE_ARRIVAL).isPresent());
        assertEquals(arrival.times().get(FlightEventKind.LANDING).orElseThrow().estimated().valueOrNull()
                        .plusSeconds(660),
                arrival.times().get(FlightEventKind.GATE_ARRIVAL).orElseThrow().estimated().valueOrNull());
    }

    @Test
    void invalidTimestampsAreInvalidNotMissing() {
        JsonFlightNormaliser alpha = new JsonFlightNormaliser(alphaSpec());
        NormalisationResult r = alpha.normalise(JSON.readTree("""
                        {"id":"X1","flightno":"XX0001","dir":"DEPARTURE",
                         "scheduledDate":"2026-11-16","std":"2026-13-99T99:00:00","status":"SCH"}
                        """), Instant.now());
        assertNotNull(r.occurrence(), "explicit scheduledDate fallback keeps the record identifiable");
        assertTrue(r.issues().stream().anyMatch(i -> i.fieldPath().equals("std")
                        && i.type() == NormalisationIssue.IssueType.INVALID),
                "broken timestamp must be INVALID, not MISSING");
        assertEquals(FieldValue.State.INVALID,
                r.occurrence().times().get(FlightEventKind.OFFBLOCK).orElseThrow().scheduled().state());
    }

    @Test
    void snapshotTypeFollowsConfiguration() {
        assertEquals(com.cloudnova.airport.contracts.flight.SnapshotType.FULL,
                new JsonFlightNormaliser(alphaSpec()).snapshotType());
        MappingSpec partial = MappingSpec.builder("testprovider-partial", "testtenant", "AMS",
                        "http://localhost:9999", "Europe/Amsterdam")
                .trustedHosts("localhost")
                .partialUpdates(true)
                .build();
        assertEquals(com.cloudnova.airport.contracts.flight.SnapshotType.PARTIAL,
                new JsonFlightNormaliser(partial).snapshotType());
    }

    @Test
    void untrustedHostIsBlockedByTransport() {
        var spec = MappingSpec.builder("testprovider", "testtenant", "AMS", "http://localhost:9999",
                        "Europe/Amsterdam")
                .trustedHosts("localhost")
                .build();
        var transport = new RestrictedHttpTransport(java.util.Map.of(), spec.trustedEndpointHosts(),
                java.time.Duration.ofSeconds(2));
        var provider = new AirportFlightProvider.HttpRequest("GET",
                "http://169.254.169.254/latest/meta-data/", java.util.Map.of(), null);
        var e = org.junit.jupiter.api.Assertions.assertThrows(
                AirportFlightProvider.ProviderException.class, () -> transport.send(provider));
        assertTrue(e.getMessage().contains("Blocked outbound request"));
    }
}
