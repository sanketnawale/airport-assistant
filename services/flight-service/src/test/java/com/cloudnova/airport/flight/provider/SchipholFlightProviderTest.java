package com.cloudnova.airport.flight.provider;

import com.cloudnova.airport.contracts.flight.AirportFlightProvider;
import com.cloudnova.airport.contracts.flight.AirportFlightProvider.HttpRequest;
import com.cloudnova.airport.contracts.flight.AirportFlightProvider.HttpResponse;
import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.FieldValue;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightEventKind;
import com.cloudnova.airport.contracts.flight.FlightQuery;
import com.cloudnova.airport.contracts.flight.FlightQueryPage;
import com.cloudnova.airport.contracts.flight.FlightStatus;
import com.cloudnova.airport.contracts.flight.NormalisationIssue;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the Schiphol v4 connector using an in-process fake
 * transport. No network calls are made; the request shapes and error handling
 * follow the officially verified v4 documentation.
 */
class SchipholFlightProviderTest {

    private static final String BASE = "https://api.schiphol.nl/public/public-flights/v4";
    private static final String TOKEN_URL = "https://api.auth.schiphol.nl/oauth/token";
    private static final Instant NOW = Instant.parse("2026-11-16T00:00:00Z");

    private static final String DEPARTURE = """
            {
              "id": "141988470640710484",
              "flightName": "KL672",
              "mainFlight": "KL672",
              "flightNumber": 672,
              "prefixIATA": "KL",
              "prefixICAO": "KLM",
              "flightDirection": "D",
              "scheduleDate": "2026-11-16",
              "scheduleDateTime": "2026-11-16T15:25:00.000+01:00",
              "publicEstimatedOffBlockTime": "2026-11-16T15:40:00.000+01:00",
              "actualOffBlockTime": null,
              "expectedTimeBoarding": "2026-11-16T14:55:00.000+01:00",
              "terminal": 1,
              "gate": "D12",
              "route": {"destinations": ["AMS", "LHR"], "eu": "E", "visa": false},
              "publicFlightState": {"flightStates": ["BRD"]},
              "codeshares": {"codeshares": ["KL672", "AF1234"]},
              "lastUpdatedAt": "2026-11-16T14:50:00.000+01:00",
              "schemaVersion": "4.2.0"
            }
            """;

    @Test
    void mapsDepartureFieldsCodesharesAndTimes() {
        FakeTransport transport = new FakeTransport();
        transport.token = request -> json(200, "{\"access_token\":\"token-1\",\"expires_in\":1800}");
        transport.api = request -> json(200, "{\"flights\":[" + DEPARTURE + "]}");

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        FlightQueryPage page = provider.queryOccurrences(query(FlightDirection.DEPARTURE, "KL672"));

        assertEquals(1, page.items().size());
        CanonicalFlightOccurrence flight = page.items().get(0).occurrence();
        assertNotNull(flight);
        assertEquals("ams-demo", flight.tenantId());
        assertEquals("schiphol", flight.identity().providerId());
        assertEquals("KL672", flight.identity().operatingFlightNumber());
        assertEquals("2026-11-16", flight.identity().scheduledDate());
        assertEquals(FlightDirection.DEPARTURE, flight.direction());
        assertEquals("141988470640710484", flight.providerFlightId());
        assertEquals("AMS", flight.originIata().valueOrNull());
        assertEquals("LHR", flight.destinationIata().valueOrNull());
        assertEquals(FieldValue.State.MISSING, flight.originIcao().state());
        assertEquals("1", flight.terminal().valueOrNull());
        assertEquals("D12", flight.gate().valueOrNull());
        assertEquals(FlightStatus.BOARDING, flight.status());
        assertEquals("BRD", flight.sourceStatus().valueOrNull());
        assertEquals(Instant.parse("2026-11-16T13:50:00Z"),
                flight.sourceUpdatedAt().valueOrNull());

        assertEquals(1, flight.marketingCodeshares().size());
        assertEquals("AF1234", flight.marketingCodeshares().get(0).flightNumber());
        assertEquals("AF", flight.marketingCodeshares().get(0).airlineIata());

        var offblock = flight.times().get(FlightEventKind.OFFBLOCK).orElseThrow();
        assertEquals(Instant.parse("2026-11-16T14:25:00Z"), offblock.scheduled().valueOrNull());
        assertEquals(Instant.parse("2026-11-16T14:40:00Z"), offblock.estimated().valueOrNull());
        assertEquals(FieldValue.State.CLEARED, offblock.actual().state());
        assertEquals(Instant.parse("2026-11-16T13:55:00Z"),
                flight.times().get(FlightEventKind.BOARDING_START).orElseThrow()
                        .estimated().valueOrNull());

        HttpRequest listRequest = transport.requests.stream()
                .filter(r -> r.url().contains("/flights?"))
                .findFirst().orElseThrow();
        assertTrue(listRequest.url().contains("scheduleDate=2026-11-16"));
        assertTrue(listRequest.url().contains("flightDirection=D"));
        assertTrue(listRequest.url().contains("flightName=KL672"));
        assertTrue(listRequest.url().contains("page=0"));
        assertEquals("Bearer token-1", listRequest.headers().get("Authorization"));

        HttpRequest tokenRequest = transport.requests.stream()
                .filter(r -> r.url().equals(TOKEN_URL))
                .findFirst().orElseThrow();
        String form = new String(tokenRequest.body(), StandardCharsets.UTF_8);
        assertTrue(form.contains("grant_type=client_credentials"));
        assertTrue(form.contains("audience=https%3A%2F%2Fapi.schiphol.nl%2Fpublic"));
    }

    @Test
    void mapsArrivalRouteBaggageAndStatusPrecedence() {
        String arrival = """
                {
                  "id": "42",
                  "flightName": "KL1235",
                  "flightDirection": "A",
                  "scheduleDate": "2026-11-16",
                  "scheduleDateTime": "2026-11-16T10:15:00.000+01:00",
                  "estimatedLandingTime": "2026-11-16T10:30:00.000+01:00",
                  "expectedTimeOnBelt": "2026-11-16T10:55:00.000+01:00",
                  "terminal": 3,
                  "route": {"destinations": ["JFK", "AMS"]},
                  "baggageClaim": {"belts": ["4", "5"]},
                  "publicFlightState": {"flightStates": ["SCH", "LND", "FIB"]}
                }
                """;
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> json(200, "{\"flights\":[" + arrival + "]}");

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        CanonicalFlightOccurrence flight = provider.queryOccurrences(
                query(FlightDirection.ARRIVAL, "KL1235")).items().get(0).occurrence();

        assertEquals(FlightDirection.ARRIVAL, flight.direction());
        assertEquals("JFK", flight.originIata().valueOrNull());
        assertEquals("AMS", flight.destinationIata().valueOrNull());
        assertEquals("4,5", flight.baggageBelt().valueOrNull());
        assertEquals(FlightStatus.LANDED, flight.status());
        assertEquals(Instant.parse("2026-11-16T09:55:00Z"),
                flight.times().get(FlightEventKind.BAGGAGE_READY).orElseThrow()
                        .estimated().valueOrNull());
        assertEquals("SCH,LND,FIB", flight.sourceStatus().valueOrNull());
    }

    @Test
    void refreshesTokenOnUnauthorizedAndRetriesOnce() {
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token(transport.tokenCalls == 1 ? "token-1" : "token-2");
        transport.api = request -> {
            if (transport.apiCalls == 1) {
                return json(401, "{}");
            }
            return json(200, "{\"flights\":[]}");
        };

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        provider.queryOccurrences(query(FlightDirection.DEPARTURE, "KL672"));

        assertEquals(2, transport.tokenCalls);
        assertEquals(2, transport.apiCalls);
        assertEquals("Bearer token-2", transport.requests.stream()
                .filter(r -> r.url().contains("/flights?"))
                .skip(1).findFirst().orElseThrow().headers().get("Authorization"));
    }

    @Test
    void invalidCredentialsAreNotRetried() {
        FakeTransport transport = new FakeTransport();
        transport.token = request -> json(401, "{\"error\":\"invalid_client\"}");

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        assertThrows(AirportFlightProvider.ProviderAuthException.class,
                () -> provider.queryOccurrences(query(FlightDirection.DEPARTURE, "KL672")));
        assertEquals(1, transport.tokenCalls);
        assertEquals(0, transport.apiCalls);
    }

    @Test
    void rateLimitCarriesRetryAfterAndIsNotRetriedImmediately() {
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> json(429, "{}", Map.of("Retry-After", List.of("42")));

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        var error = assertThrows(AirportFlightProvider.ProviderQuotaException.class,
                () -> provider.queryOccurrences(query(FlightDirection.DEPARTURE, "KL672")));
        assertEquals(Optional.of(Duration.ofSeconds(42)), error.retryAfter());
        assertEquals(1, transport.apiCalls);
    }

    @Test
    void timeoutIsRetriedOnce() {
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> {
            if (transport.apiCalls == 1) {
                throw new AirportFlightProvider.ProviderUnavailableException("timed out");
            }
            return json(200, "{\"flights\":[" + DEPARTURE + "]}");
        };

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        FlightQueryPage page = provider.queryOccurrences(query(FlightDirection.DEPARTURE, "KL672"));
        assertEquals(1, page.items().size());
        assertEquals(2, transport.apiCalls);
    }

    @Test
    void followsLinkHeaderForNextPageAndKeepsFilters() {
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> json(200, "{\"flights\":[" + DEPARTURE + "]}", Map.of(
                "Link", List.of("<" + BASE + "/flights?scheduleDate=2026-11-16&page=1>; rel=\"next\", "
                        + "<" + BASE + "/flights?scheduleDate=2026-11-16&page=9>; rel=\"last\"")));

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        FlightQueryPage first = provider.queryOccurrences(query(FlightDirection.DEPARTURE, "KL672"));
        assertEquals("1", first.nextCursor());
        assertTrue(first.hasMore());

        FlightQueryPage second = provider.queryOccurrences(new FlightQuery(
                "ams-demo", FlightDirection.DEPARTURE, "2026-11-16", 200, "1", "KL672"));
        assertNotNull(second);
        HttpRequest lastRequest = transport.requests.get(transport.requests.size() - 1);
        assertTrue(lastRequest.url().contains("page=1"));
        assertTrue(lastRequest.url().contains("flightName=KL672"));
        assertTrue(lastRequest.url().contains("flightDirection=D"));
    }

    @Test
    void missingFieldsStayMissingAndUnknownStatusIsReported() {
        String sparse = """
                {
                  "id": "7",
                  "flightName": "XX999",
                  "flightDirection": "D",
                  "scheduleDate": "2026-11-16",
                  "publicFlightState": {"flightStates": ["ZZZ"]}
                }
                """;
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> json(200, "{\"flights\":[" + sparse + "]}");

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        NormalisationResult result = provider.queryOccurrences(
                query(FlightDirection.DEPARTURE, "XX999")).items().get(0);
        CanonicalFlightOccurrence flight = result.occurrence();

        assertEquals(FieldValue.State.MISSING, flight.terminal().state());
        assertEquals(FieldValue.State.MISSING, flight.gate().state());
        assertEquals(FieldValue.State.MISSING, flight.originIata().state());
        assertEquals(FieldValue.State.MISSING, flight.destinationIata().state());
        assertEquals(FlightStatus.UNKNOWN, flight.status());
        assertEquals("ZZZ", flight.sourceStatus().valueOrNull());
        assertTrue(result.issues().stream()
                .anyMatch(i -> i.type() == NormalisationIssue.IssueType.UNKNOWN_STATUS));
        assertTrue(flight.times().all().isEmpty());
    }

    @Test
    void invalidTimestampIsInvalidAndRecordStillIdentifiable() {
        String broken = """
                {
                  "id": "8",
                  "flightName": "KL900",
                  "flightDirection": "D",
                  "scheduleDate": "2026-11-16",
                  "publicEstimatedOffBlockTime": "not-a-time",
                  "publicFlightState": {"flightStates": ["SCH"]}
                }
                """;
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> json(200, "{\"flights\":[" + broken + "]}");

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        NormalisationResult result = provider.queryOccurrences(
                query(FlightDirection.DEPARTURE, "KL900")).items().get(0);
        assertEquals(FieldValue.State.INVALID,
                result.occurrence().times().get(FlightEventKind.OFFBLOCK).orElseThrow()
                        .estimated().state());
        assertTrue(result.issues().stream()
                .anyMatch(i -> i.fieldPath().equals("publicEstimatedOffBlockTime")));
    }

    @Test
    void tokenIsRefreshedProactivelyBeforeExpiry() {
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> json(200, "{\"flights\":[]}");
        MutableClock clock = new MutableClock(NOW);

        SchipholFlightProvider provider = provider(transport, clock);
        provider.queryOccurrences(query(FlightDirection.DEPARTURE, "KL672"));
        assertEquals(1, transport.tokenCalls);

        clock.advance(Duration.ofSeconds(1739));
        provider.queryOccurrences(query(FlightDirection.DEPARTURE, "KL672"));
        assertEquals(1, transport.tokenCalls, "token still valid shortly before expiry");

        clock.advance(Duration.ofSeconds(2));
        provider.queryOccurrences(query(FlightDirection.DEPARTURE, "KL672"));
        assertEquals(2, transport.tokenCalls, "token refreshed before actual expiry");
    }

    @Test
    void findByIdMapsAndHandlesNotFound() {
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> request.url().endsWith("/flights/999")
                ? json(404, "{}")
                : json(200, DEPARTURE);

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        Optional<CanonicalFlightOccurrence> found = provider.findByProviderFlightId(
                "ams-demo", "141988470640710484", FlightDirection.DEPARTURE);
        assertTrue(found.isPresent());
        assertEquals("KL672", found.orElseThrow().operating().flightNumber());

        assertTrue(provider.findByProviderFlightId("ams-demo", "999",
                FlightDirection.DEPARTURE).isEmpty());
    }

    @Test
    void serverErrorIsRetriedOnceThenSurfaced() {
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> json(503, "{}");

        SchipholFlightProvider provider = provider(transport, new MutableClock(NOW));
        assertThrows(AirportFlightProvider.ProviderUnavailableException.class,
                () -> provider.queryOccurrences(query(FlightDirection.DEPARTURE, "KL672")));
        assertEquals(2, transport.apiCalls);
    }

    @Test
    void departureStatusVocabularyIsFullyCovered() {
        for (String code : List.of("SCH", "DEL", "WIL", "GTO", "BRD", "GCL", "GTD", "DEP", "CNX", "TOM")) {
            assertEquals(FieldValue.State.PRESENT, statusFor(code).sourceStatus().state(), code);
            assertFalse(statusFor(code).status() == FlightStatus.UNKNOWN, code);
        }
        for (String code : List.of("SCH", "AIR", "EXP", "FIR", "LND", "FIB", "ARR", "DIV", "CNX", "TOM")) {
            assertEquals(FieldValue.State.PRESENT, statusForArrival(code).sourceStatus().state(), code);
            assertFalse(statusForArrival(code).status() == FlightStatus.UNKNOWN, code);
        }
        assertEquals(FlightStatus.UNKNOWN, statusFor("GCH").status(),
                "gate change has no canonical state and must not downgrade status");
    }

    private CanonicalFlightOccurrence statusFor(String code) {
        String record = "{\"id\":\"1\",\"flightName\":\"KL1\",\"flightDirection\":\"D\","
                + "\"scheduleDate\":\"2026-11-16\",\"publicFlightState\":{\"flightStates\":[\""
                + code + "\"]}}";
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> json(200, "{\"flights\":[" + record + "]}");
        return provider(transport, new MutableClock(NOW))
                .queryOccurrences(query(FlightDirection.DEPARTURE, "KL1"))
                .items().get(0).occurrence();
    }

    private CanonicalFlightOccurrence statusForArrival(String code) {
        String record = "{\"id\":\"1\",\"flightName\":\"KL1\",\"flightDirection\":\"A\","
                + "\"scheduleDate\":\"2026-11-16\",\"publicFlightState\":{\"flightStates\":[\""
                + code + "\"]}}";
        FakeTransport transport = new FakeTransport();
        transport.token = request -> token();
        transport.api = request -> json(200, "{\"flights\":[" + record + "]}");
        return provider(transport, new MutableClock(NOW))
                .queryOccurrences(query(FlightDirection.ARRIVAL, "KL1"))
                .items().get(0).occurrence();
    }

    private SchipholFlightProvider provider(FakeTransport transport, Clock clock) {
        return new SchipholFlightProvider("ams-demo", BASE, TOKEN_URL,
                "https://api.schiphol.nl/public", "client-id", "client-secret",
                transport, clock, duration -> { });
    }

    private FlightQuery query(FlightDirection direction, String flightNumber) {
        return new FlightQuery("ams-demo", direction, "2026-11-16", 200, null, flightNumber);
    }

    private static HttpResponse token() {
        return token("token-1");
    }

    private static HttpResponse token(String value) {
        return json(200, "{\"access_token\":\"" + value + "\",\"expires_in\":1800}");
    }

    private static HttpResponse json(int status, String body) {
        return json(status, body, Map.of());
    }

    private static HttpResponse json(int status, String body, Map<String, List<String>> headers) {
        Map<String, List<String>> all = new LinkedHashMap<>(headers);
        all.putIfAbsent("Content-Type", List.of("application/json"));
        return new HttpResponse(status, all, body.getBytes(StandardCharsets.UTF_8));
    }

    private static final class FakeTransport implements AirportFlightProvider.HttpTransport {
        final List<HttpRequest> requests = new ArrayList<>();
        Function<HttpRequest, HttpResponse> token = request -> token();
        Function<HttpRequest, HttpResponse> api = request -> json(200, "{\"flights\":[]}");
        int tokenCalls;
        int apiCalls;

        @Override
        public HttpResponse send(HttpRequest request) {
            requests.add(request);
            if (request.url().equals(TOKEN_URL)) {
                tokenCalls++;
                return token.apply(request);
            }
            apiCalls++;
            return api.apply(request);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
