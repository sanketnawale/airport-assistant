package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.AirportFlightProvider;
import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightQuery;
import com.cloudnova.airport.flight.provider.ProviderRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Read-only flight lookup used by the passenger bot before a subscription is
 * confirmed. It deliberately does not persist anything: a subscriber may
 * search several flights before choosing one, and provider data retention is
 * an explicit policy decision. The shared occurrence is created only by
 * {@link SubscriptionCoordinator#subscribe}.
 */
@Service
public class FlightSearchService {

    /** One provider page is enough for a flight-number search; cap retries. */
    private static final int MAX_PAGES = 2;

    private static final int ROUTE_PAGES_PER_CALL = 3;

    private final ProviderRegistry providers;
    private final Map<String, CacheEntry> routeCache = new ConcurrentHashMap<>();
    private final long routeCacheTtlMillis = 30_000L;
    private final int routeCacheMaxEntries = 200;

    private record CacheEntry(long createdAtMillis, RouteResult result) {}

    public FlightSearchService(ProviderRegistry providers) {
        this.providers = providers;
    }

    public List<Map<String, Object>> search(String tenantId, String providerId,
                                            String operatingFlightNumber, String scheduledDate,
                                            String directionName) {
        AirportFlightProvider provider = providers.get(providerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Unknown provider " + providerId));
        if (!provider.tenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Provider '" + providerId + "' is configured for tenant '"
                            + provider.tenantId() + "'");
        }
        String flightNumber = normalise(operatingFlightNumber);
        LocalDate date;
        try {
            date = LocalDate.parse(scheduledDate);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "scheduledDate must be yyyy-MM-dd");
        }

        List<FlightDirection> directions = new ArrayList<>(2);
        if (directionName == null || directionName.isBlank()) {
            directions.add(FlightDirection.DEPARTURE);
            directions.add(FlightDirection.ARRIVAL);
        } else {
            try {
                directions.add(FlightDirection.valueOf(directionName.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown direction");
            }
        }

        Map<String, Map<String, Object>> found = new LinkedHashMap<>();
        for (FlightDirection direction : directions) {
            String cursor = null;
            int pages = 0;
            do {
                var page = provider.queryOccurrences(new FlightQuery(
                        tenantId, direction, date.toString(), 20, cursor, flightNumber));
                for (var result : page.items()) {
                    CanonicalFlightOccurrence occurrence = result.occurrence();
                    if (occurrence == null
                            || !occurrence.tenantId().equals(tenantId)
                            || !occurrence.identity().providerId().equals(providerId)
                            || !occurrence.operating().flightNumber().equals(flightNumber)
                            || !occurrence.identity().scheduledDate().equals(date.toString())
                            || occurrence.direction() != direction) {
                        continue;
                    }
                    String key = occurrence.providerFlightId() + "|" + direction;
                    found.putIfAbsent(key, InternalViews.view(occurrence, null));
                }
                cursor = page.nextCursor();
                pages++;
            } while (cursor != null && pages < MAX_PAGES);
        }
        return List.copyOf(found.values());
    }

    public record RouteResult(List<Map<String, Object>> items, String nextCursor, boolean truncated) {
    }

    public RouteResult searchRoute(String tenantId, String providerId, String scheduledDate,
                                   String directionName, String originIata, String destinationIata,
                                   String timeWindowName, String cursor, int limit) {
        AirportFlightProvider provider = providers.get(providerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Unknown provider " + providerId));
        if (!provider.tenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Provider '" + providerId + "' is configured for tenant '" + provider.tenantId() + "'");
        }
        if (originIata == null || destinationIata == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "route search requires originIata and destinationIata");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(scheduledDate);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "scheduledDate must be yyyy-MM-dd");
        }
        FlightDirection direction;
        try {
            direction = FlightDirection.valueOf(directionName.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown direction");
        }
        if (limit < 1 || limit > 10) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and 10");
        }
        TimeWindow timeWindow = TimeWindow.fromName(timeWindowName);
        String cacheKey = tenantId + "|" + providerId + "|" + date + "|" + direction + "|" + originIata
                + "|" + destinationIata + "|" + (timeWindow == null ? "" : timeWindow.name())
                + "|" + (cursor == null ? "" : cursor) + "|" + limit;
        RouteResult cached = cached(cacheKey);
        if (cached != null) {
            return cached;
        }

        List<Map<String, Object>> collected = new ArrayList<>();
        String next = cursor;
        int pages = 0;
        boolean truncated = false;
        while (pages < ROUTE_PAGES_PER_CALL) {
            FlightQuery query = new FlightQuery(tenantId, direction, date.toString(), 20, next,
                    null, originIata, destinationIata);
            var page = provider.queryOccurrences(query);
            for (var result : page.items()) {
                CanonicalFlightOccurrence occurrence = result.occurrence();
                if (!matchesRoute(occurrence, tenantId, providerId, direction, originIata,
                        destinationIata, date, timeWindow)) {
                    continue;
                }
                collected.add(InternalViews.view(occurrence, null));
                if (collected.size() >= limit) {
                    break;
                }
            }
            pages++;
            if (collected.size() >= limit) {
                next = page.nextCursor();
                truncated = next != null;
                break;
            }
            next = page.nextCursor();
            if (next == null) {
                break;
            }
        }
        RouteResult result = new RouteResult(List.copyOf(collected), next, truncated);
        cache(cacheKey, result);
        return result;
    }

    private boolean matchesRoute(CanonicalFlightOccurrence occurrence, String tenantId, String providerId,
                                 FlightDirection direction, String originIata, String destinationIata,
                                 LocalDate date, TimeWindow timeWindow) {
        if (occurrence == null || !occurrence.tenantId().equals(tenantId)
                || !occurrence.identity().providerId().equals(providerId)
                || occurrence.direction() != direction
                || !occurrence.identity().scheduledDate().equals(date.toString())) {
            return false;
        }
        String origin = occurrence.originIata().valueOrNull();
        String destination = occurrence.destinationIata().valueOrNull();
        if (!originIata.equals(origin) || !destinationIata.equals(destination)) {
            return false;
        }
        if (timeWindow != null) {
            Instant scheduled = occurrence.primaryScheduledTime().orElse(null);
            if (scheduled == null) {
                return false;
            }
            ZonedDateTime zoned = scheduled.atZone(ZoneId.of(occurrence.airportTimezone()));
            LocalTime local = zoned.toLocalTime();
            if (!timeWindow.contains(local)) {
                return false;
            }
        }
        return true;
    }

    private RouteResult cached(String key) {
        CacheEntry entry = routeCache.get(key);
        if (entry == null) {
            return null;
        }
        if (System.currentTimeMillis() - entry.createdAtMillis() > routeCacheTtlMillis) {
            routeCache.remove(key);
            return null;
        }
        return entry.result();
    }

    private void cache(String key, RouteResult result) {
        if (routeCache.size() >= routeCacheMaxEntries && !routeCache.containsKey(key)) {
            routeCache.keySet().stream().findFirst().ifPresent(routeCache::remove);
        }
        routeCache.put(key, new CacheEntry(System.currentTimeMillis(), result));
    }

    enum TimeWindow {
        MORNING(LocalTime.of(6, 0), LocalTime.of(12, 0)),
        AFTERNOON(LocalTime.of(12, 0), LocalTime.of(18, 0)),
        EVENING(LocalTime.of(18, 0), LocalTime.of(23, 59, 59)),
        NIGHT(LocalTime.of(0, 0), LocalTime.of(6, 0));

        private final LocalTime start;
        private final LocalTime end;

        TimeWindow(LocalTime start, LocalTime end) {
            this.start = start;
            this.end = end;
        }

        boolean contains(LocalTime time) {
            return !time.isBefore(start) && time.isBefore(end);
        }

        static TimeWindow fromName(String name) {
            if (name == null || name.isBlank()) {
                return null;
            }
            try {
                return TimeWindow.valueOf(name.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    private static String normalise(String value) {
        if (value == null) {
            return "";
        }
        return value.replace(" ", "").toUpperCase(Locale.ROOT);
    }
}
