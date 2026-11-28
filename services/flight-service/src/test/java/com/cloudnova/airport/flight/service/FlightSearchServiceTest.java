package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.AirportFlightProvider;
import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.EventTimestamps;
import com.cloudnova.airport.contracts.flight.FieldValue;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightQuery;
import com.cloudnova.airport.contracts.flight.FlightQueryPage;
import com.cloudnova.airport.contracts.flight.FlightStatus;
import com.cloudnova.airport.contracts.flight.FreshnessState;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import com.cloudnova.airport.contracts.flight.OccurrenceIdentity;
import com.cloudnova.airport.contracts.flight.ProviderCapabilities;
import com.cloudnova.airport.contracts.flight.SnapshotType;
import com.cloudnova.airport.flight.provider.ProviderRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Read-only search behaviour; no persistence or network. */
class FlightSearchServiceTest {

    private final FakeProvider provider = new FakeProvider();
    private final ProviderRegistry registry = mock(ProviderRegistry.class);
    private final FlightSearchService service = new FlightSearchService(registry);

    @Test
    void searchesBothDirectionsWhenUnspecifiedAndFiltersExactMatches() {
        when(registry.get("mock-alpha")).thenReturn(Optional.of(provider));
        provider.pages.put(FlightDirection.DEPARTURE, List.of(
                result(occurrence("KL1234", "2026-11-16", FlightDirection.DEPARTURE)),
                result(occurrence("KL9999", "2026-11-16", FlightDirection.DEPARTURE))));
        provider.pages.put(FlightDirection.ARRIVAL, List.of(
                result(occurrence("KL1234", "2026-11-16", FlightDirection.ARRIVAL))));

        List<Map<String, Object>> found = service.search("ams-demo", "mock-alpha",
                "kl 1234", "2026-11-16", null);

        assertThat(found).hasSize(2);
        assertThat(found).extracting(m -> m.get("direction"))
                .containsExactlyInAnyOrder("DEPARTURE", "ARRIVAL");
        assertThat(provider.queries).extracting(FlightQuery::direction)
                .containsExactly(FlightDirection.DEPARTURE, FlightDirection.ARRIVAL);
        assertThat(provider.queries).allSatisfy(q ->
                assertThat(q.operatingFlightNumber()).isEqualTo("KL1234"));
    }

    @Test
    void directionFilterQueriesOnlyThatDirection() {
        when(registry.get("mock-alpha")).thenReturn(Optional.of(provider));
        provider.pages.put(FlightDirection.ARRIVAL, List.of(
                result(occurrence("KL1234", "2026-11-16", FlightDirection.ARRIVAL))));

        List<Map<String, Object>> found = service.search("ams-demo", "mock-alpha",
                "KL1234", "2026-11-16", "arrival");

        assertThat(found).hasSize(1);
        assertThat(provider.queries).extracting(FlightQuery::direction)
                .containsExactly(FlightDirection.ARRIVAL);
    }

    @Test
    void capsSearchAtTwoPages() {
        when(registry.get("mock-alpha")).thenReturn(Optional.of(provider));
        provider.alwaysHasNext = true;
        provider.pages.put(FlightDirection.DEPARTURE, List.of(
                result(occurrence("KL1234", "2026-11-16", FlightDirection.DEPARTURE))));

        service.search("ams-demo", "mock-alpha", "KL1234", "2026-11-16", "DEPARTURE");

        assertThat(provider.queries).hasSize(2);
    }

    @Test
    void rejectsUnknownProviderWrongTenantAndBadDate() {
        when(registry.get("mock-alpha")).thenReturn(Optional.of(provider));

        assertThatThrownBy(() -> service.search("ams-demo", "nope", "KL1234",
                "2026-11-16", null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Unknown provider");
        assertThatThrownBy(() -> service.search("other-tenant", "mock-alpha", "KL1234",
                "2026-11-16", null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("configured for tenant");
        assertThatThrownBy(() -> service.search("ams-demo", "mock-alpha", "KL1234",
                "16-11-2026", null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("yyyy-MM-dd");
    }

    private static NormalisationResult result(CanonicalFlightOccurrence occurrence) {
        return new NormalisationResult(occurrence, SnapshotType.FULL, List.of());
    }

    private static CanonicalFlightOccurrence occurrence(String flightNumber, String date,
                                                        FlightDirection direction) {
        return new CanonicalFlightOccurrence(
                "ams-demo",
                new OccurrenceIdentity("ams-demo", "mock-alpha", flightNumber, date, "AMS"),
                "AMS-" + flightNumber + "-" + date.replace("-", ""),
                new CanonicalFlightOccurrence.Airline("KL", "KLM", flightNumber),
                List.of(),
                direction,
                "AMS",
                "EHAM",
                FieldValue.missing(),
                FieldValue.missing(),
                FieldValue.missing(),
                FieldValue.missing(),
                "Europe/Amsterdam",
                new EventTimestamps(),
                FieldValue.present("1"),
                FieldValue.present("D12"),
                FieldValue.missing(),
                FieldValue.missing(),
                FlightStatus.SCHEDULED,
                FieldValue.missing(),
                FieldValue.missing(),
                Instant.parse("2026-11-16T00:00:00Z"),
                FreshnessState.CURRENT);
    }

    private static final class FakeProvider implements AirportFlightProvider {
        final Map<FlightDirection, List<NormalisationResult>> pages = new java.util.EnumMap<>(FlightDirection.class);
        final List<FlightQuery> queries = new ArrayList<>();
        boolean alwaysHasNext;

        @Override
        public String id() {
            return "mock-alpha";
        }

        @Override
        public String tenantId() {
            return "ams-demo";
        }

        @Override
        public ProviderCapabilities capabilities() {
            return new ProviderCapabilities(true, false, true, false, false, false,
                    60, java.util.Set.of("status", "gate"));
        }

        @Override
        public void initialise() {
        }

        @Override
        public FlightQueryPage queryOccurrences(FlightQuery query) {
            queries.add(query);
            return new FlightQueryPage(pages.getOrDefault(query.direction(), List.of()),
                    alwaysHasNext ? "next-page" : null, alwaysHasNext, SnapshotType.FULL);
        }
    }
}
