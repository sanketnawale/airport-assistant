package com.cloudnova.airport.passenger.service;

import com.cloudnova.airport.passenger.media.MediaTextExtractor;
import com.cloudnova.airport.passenger.config.AppProperties;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class FlightDiscoveryParser {

    public enum Status {
        READY, NEEDS_FLIGHT, NEEDS_DATE, AMBIGUOUS_DATE, AMBIGUOUS_PLACE,
        OUT_OF_SCOPE, CONFLICTING, NO_TEXT
    }

    public record Discovery(Status status, String flightNumber, LocalDate date,
                            String originIata, String destinationIata, String direction,
                            String timeWindow, List<String> placeCandidates, String placeRole,
                            String outOfScopeRoute) {
    }

    private static final Pattern TODAY = Pattern.compile("\\b(today)\\b");
    private static final Pattern TOMORROW = Pattern.compile("\\b(tomorrow)\\b");
    private static final Pattern MORNING = Pattern.compile("\\b(morning)\\b");
    private static final Pattern AFTERNOON = Pattern.compile("\\b(afternoon)\\b");
    private static final Pattern EVENING = Pattern.compile("\\b(evening)\\b");
    private static final Pattern NIGHT = Pattern.compile("\\b(night)\\b");
    private static final Pattern FROM_BEFORE = Pattern.compile("\\bfrom\\s+$");
    private static final Pattern TO_BEFORE = Pattern.compile("\\bto\\s+$");

    private final AirportCatalogue catalogue;
    private final MediaTextExtractor extractor;
    private final ZoneId airportZone;

    public FlightDiscoveryParser(AirportCatalogue catalogue, MediaTextExtractor extractor,
                                 AppProperties properties) {
        this.catalogue = catalogue;
        this.extractor = extractor;
        this.airportZone = ZoneId.of(properties.getTelegram().getTimezone());
    }

    public Discovery parse(String text, String configuredAirportIata, Clock clock) {
        String value = text == null ? "" : text.trim();
        if (value.isBlank()) {
            return new Discovery(Status.NO_TEXT, null, null, null, null, null, null,
                    List.of(), null, null);
        }
        MediaTextExtractor.Extraction base = extractor.extract(value, configuredAirportIata);
        if (base.status() == MediaTextExtractor.Status.OTHER_AIRPORT) {
            return new Discovery(Status.OUT_OF_SCOPE, null, null, null, null, null, null,
                    List.of(), null, base.otherAirport());
        }
        if (base.status() == MediaTextExtractor.Status.NO_TEXT) {
            return new Discovery(Status.NO_TEXT, null, null, null, null, null, null,
                    List.of(), null, null);
        }

        LocalDate relativeDate = relativeDate(value, clock);
        LocalDate explicitDate = base.date();
        LocalDate date = explicitDate != null ? explicitDate : relativeDate;
        boolean ambiguousDate = base.status() == MediaTextExtractor.Status.AMBIGUOUS_DATE
                || (relativeDate != null && explicitDate != null && !relativeDate.equals(explicitDate));
        if (ambiguousDate) {
            return new Discovery(Status.AMBIGUOUS_DATE, base.flightNumber(), null, null, null,
                    base.direction(), timeWindow(value), List.of(), null, null);
        }

        String timeWindow = timeWindow(value);
        String flightNumber = base.flightNumber();
        String direction = base.direction();

        List<AirportCatalogue.Mention> mentions = catalogue.findMentions(value);
        Route route = resolveRoute(value, mentions, configuredAirportIata);
        if (route.status() != null) {
            return route.toDiscovery(flightNumber, date, direction, timeWindow);
        }
        if (route.placeRole() != null) {
            return new Discovery(Status.AMBIGUOUS_PLACE, flightNumber, date,
                    route.originIata(), route.destinationIata(), route.direction(), timeWindow,
                    route.candidates(), route.placeRole(), null);
        }

        if (flightNumber != null) {
            return date == null
                    ? new Discovery(Status.NEEDS_DATE, flightNumber, null, null, null, direction,
                            timeWindow, List.of(), null, null)
                    : new Discovery(Status.READY, flightNumber, date, null, null, direction,
                            timeWindow, List.of(), null, null);
        }
        if (route.originIata() != null && route.destinationIata() != null) {
            return date == null
                    ? new Discovery(Status.NEEDS_DATE, null, null, route.originIata(),
                            route.destinationIata(), route.direction(), timeWindow, List.of(), null, null)
                    : new Discovery(Status.READY, null, date, route.originIata(),
                            route.destinationIata(), route.direction(), timeWindow, List.of(), null, null);
        }
        if (date != null) {
            return new Discovery(Status.NEEDS_FLIGHT, null, date, null, null, direction,
                    timeWindow, List.of(), null, null);
        }
        return new Discovery(Status.NEEDS_FLIGHT, null, null, null, null, direction,
                timeWindow, List.of(), null, null);
    }

    private LocalDate relativeDate(String value, Clock clock) {
        LocalDate today = LocalDate.now(clock.withZone(airportZone));
        boolean hasTomorrow = TOMORROW.matcher(value.toLowerCase(Locale.ROOT)).find();
        boolean hasToday = TODAY.matcher(value.toLowerCase(Locale.ROOT)).find();
        if (hasTomorrow && !hasToday) {
            return today.plusDays(1);
        }
        if (hasToday && !hasTomorrow) {
            return today;
        }
        if (hasTomorrow && hasToday) {
            return null;
        }
        return null;
    }

    private String timeWindow(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        if (MORNING.matcher(lower).find()) {
            return "MORNING";
        }
        if (AFTERNOON.matcher(lower).find()) {
            return "AFTERNOON";
        }
        if (EVENING.matcher(lower).find()) {
            return "EVENING";
        }
        if (NIGHT.matcher(lower).find()) {
            return "NIGHT";
        }
        return null;
    }

    private Route resolveRoute(String value, List<AirportCatalogue.Mention> mentions,
                               String configuredAirportIata) {
        if (mentions.isEmpty()) {
            return Route.none();
        }
        if (mentions.size() >= 2) {
            AirportCatalogue.Mention first = mentions.get(0);
            AirportCatalogue.Mention second = mentions.get(1);
            boolean firstIsAirport = first.place().codes().contains(configuredAirportIata);
            boolean secondIsAirport = second.place().codes().contains(configuredAirportIata);
            if (firstIsAirport && secondIsAirport) {
                return Route.conflict();
            }
            if (firstIsAirport) {
                if (second.hasMultipleAirports()) {
                    return Route.ambiguous(configuredAirportIata, null, "DEPARTURE",
                            "DESTINATION", second.codes());
                }
                return Route.resolved(configuredAirportIata, second.codes().get(0), "DEPARTURE");
            }
            if (secondIsAirport) {
                if (first.hasMultipleAirports()) {
                    return Route.ambiguous(null, configuredAirportIata, "ARRIVAL",
                            "ORIGIN", first.codes());
                }
                return Route.resolved(first.codes().get(0), configuredAirportIata, "ARRIVAL");
            }
            return Route.outOfScope(first.place().city(), second.place().city());
        }

        AirportCatalogue.Mention only = mentions.get(0);
        boolean mentionedAirport = only.place().codes().contains(configuredAirportIata);
        String before = mentionsPatternBefore(value, only);
        boolean from = before != null && FROM_BEFORE.matcher(before.toLowerCase(Locale.ROOT) + " ").find();
        boolean to = before != null
                && TO_BEFORE.matcher(before.toLowerCase(Locale.ROOT)).find();
        if (mentionedAirport) {
            return Route.none();
        }
        if (to && !from) {
            if (only.hasMultipleAirports()) {
                return Route.ambiguous(configuredAirportIata, null, "DEPARTURE",
                        "DESTINATION", only.codes());
            }
            return Route.resolved(configuredAirportIata, only.codes().get(0), "DEPARTURE");
        }
        if (from && !to) {
            if (only.hasMultipleAirports()) {
                return Route.ambiguous(null, configuredAirportIata, "ARRIVAL",
                        "ORIGIN", only.codes());
            }
            return Route.resolved(only.codes().get(0), configuredAirportIata, "ARRIVAL");
        }
        if (!to && !from && only.hasMultipleAirports()) {
            return Route.needsDirection(only.codes());
        }
        if (!to && !from) {
            return Route.none();
        }
        return Route.none();
    }

    private String mentionsPatternBefore(String value, AirportCatalogue.Mention mention) {
        if (mention.start() <= 0) {
            return "";
        }
        return value.substring(0, mention.start());
    }

    private record Route(Status status, String originIata, String destinationIata, String direction,
                         String placeRole, List<String> candidates, String outOfScopeRoute) {

        static Route none() {
            return new Route(null, null, null, null, null, List.of(), null);
        }

        static Route conflict() {
            return new Route(Status.CONFLICTING, null, null, null, null, List.of(), null);
        }

        static Route outOfScope(String a, String b) {
            return new Route(Status.OUT_OF_SCOPE, null, null, null, null, List.of(), a + " to " + b);
        }

        static Route resolved(String origin, String destination, String direction) {
            return new Route(null, origin, destination, direction, null, List.of(), null);
        }

        static Route ambiguous(String origin, String destination, String direction, String role,
                              List<String> candidates) {
            return new Route(null, origin, destination, direction, role, candidates, null);
        }

        static Route needsDirection(List<String> candidates) {
            return new Route(null, null, null, null, "PLACE", candidates, null);
        }

        Discovery toDiscovery(String flightNumber, LocalDate date, String direction, String timeWindow) {
            return switch (status) {
                case AMBIGUOUS_DATE -> new Discovery(status, flightNumber, null, null, null,
                        direction, timeWindow, List.of(), null, null);
                case AMBIGUOUS_PLACE -> new Discovery(status, flightNumber, date, originIata,
                        destinationIata, direction, timeWindow, candidates, placeRole, null);
                case OUT_OF_SCOPE -> new Discovery(status, flightNumber, date, null, null,
                        direction, timeWindow, List.of(), null, outOfScopeRoute);
                case CONFLICTING -> new Discovery(status, flightNumber, date, null, null,
                        direction, timeWindow, List.of(), null, null);
                case NEEDS_DATE -> new Discovery(status, flightNumber, null, null, null,
                        direction, timeWindow, List.of(), null, null);
                case NEEDS_FLIGHT -> new Discovery(status, null, date, null, null, direction,
                        timeWindow, List.of(), null, null);
                default -> new Discovery(status, flightNumber, date, null, null, direction,
                        timeWindow, List.of(), null, null);
            };
        }
    }
}
