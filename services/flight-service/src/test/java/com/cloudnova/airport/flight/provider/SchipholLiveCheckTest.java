package com.cloudnova.airport.flight.provider;

import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightEventKind;
import com.cloudnova.airport.contracts.flight.FlightQuery;
import com.cloudnova.airport.contracts.flight.FlightQueryPage;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Opt-in live check for the Java connector (not the PowerShell wrapper).
 *
 * <p>Disabled unless {@code SCHIPHOL_LIVE_CHECK=true}. It makes exactly two
 * HTTP requests on success: one OAuth token request and one flight page. It
 * asserts the connector's own retrieval/normalisation path, prints only
 * sanitised flight fields, stores no raw response and archives nothing.
 * Credentials are read from the environment by the same code path as the
 * service; no secret is printed.</p>
 *
 * <p>Optional: {@code SCHIPHOL_CHECK_FLIGHT} (default {@code HV5685}),
 * {@code SCHIPHOL_CHECK_DATE} (default today in Europe/Amsterdam).</p>
 */
class SchipholLiveCheckTest {

    @Test
    void retrievesAndNormalisesOneRealFlight() {
        Assumptions.assumeTrue("true".equalsIgnoreCase(System.getenv("SCHIPHOL_LIVE_CHECK")),
                "Set SCHIPHOL_LIVE_CHECK=true to run the live connector check");

        String clientId = System.getenv("SCHIPHOL_CLIENT_ID");
        String clientSecret = System.getenv("SCHIPHOL_CLIENT_SECRET");
        Assumptions.assumeFalse(clientId == null || clientId.isBlank()
                        || clientSecret == null || clientSecret.isBlank(),
                "SCHIPHOL_CLIENT_ID and SCHIPHOL_CLIENT_SECRET must be set");

        ZoneId amsterdam = ZoneId.of("Europe/Amsterdam");
        String flight = System.getenv().getOrDefault("SCHIPHOL_CHECK_FLIGHT", "HV5685")
                .replace(" ", "").toUpperCase();
        String date = System.getenv().getOrDefault("SCHIPHOL_CHECK_DATE",
                LocalDate.now(amsterdam).toString());

        RestrictedHttpTransport transport = new RestrictedHttpTransport(
                Map.of(), Set.of("api.schiphol.nl", "api.auth.schiphol.nl"), Duration.ofSeconds(15));
        SchipholFlightProvider provider = new SchipholFlightProvider(
                "ams",
                SchipholFlightProvider.DEFAULT_BASE_URL,
                SchipholFlightProvider.DEFAULT_TOKEN_URL,
                SchipholFlightProvider.DEFAULT_AUDIENCE,
                clientId, clientSecret, transport, Clock.systemUTC());
        provider.initialise();

        FlightQueryPage page = provider.queryOccurrences(new FlightQuery(
                "ams", FlightDirection.DEPARTURE, date, 20, null, flight));
        assertFalse(page.items().isEmpty(), "Schiphol returned no rows for " + flight + " on " + date);

        CanonicalFlightOccurrence occurrence = page.items().stream()
                .map(r -> r.occurrence())
                .filter(c -> c != null && c.operating().flightNumber().equals(flight))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No normalised occurrence for " + flight));

        assertNotNull(occurrence.providerFlightId());
        assertEquals("AMS", occurrence.airportIata());
        assertEquals("Europe/Amsterdam", occurrence.airportTimezone());
        assertEquals(date, occurrence.identity().scheduledDate());
        assertEquals(FlightDirection.DEPARTURE, occurrence.direction());
        assertNotNull(occurrence.retrievedAt());
        assertNotNull(occurrence.status());

        var scheduled = occurrence.times().get(FlightEventKind.OFFBLOCK)
                .map(t -> t.scheduled().valueOrNull())
                .orElse(null);
        System.out.println("LIVE SCHIPHOL OK flight=" + occurrence.operating().flightNumber()
                + " date=" + occurrence.identity().scheduledDate()
                + " direction=" + occurrence.direction()
                + " status=" + occurrence.status()
                + " sourceStatus=" + occurrence.sourceStatus().valueOrNull()
                + " providerFlightId=" + occurrence.providerFlightId()
                + " origin=" + occurrence.originIata().valueOrNull()
                + " destination=" + occurrence.destinationIata().valueOrNull()
                + " terminal=" + occurrence.terminal().valueOrNull()
                + " gate=" + occurrence.gate().valueOrNull()
                + " scheduledOffBlock=" + scheduled
                + " retrievedAt=" + occurrence.retrievedAt());
    }
}
