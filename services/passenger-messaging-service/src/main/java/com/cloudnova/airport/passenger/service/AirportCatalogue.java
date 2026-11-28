package com.cloudnova.airport.passenger.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Maintained destination catalogue: city and airport aliases with explicit
 * multi-airport cities. This is the only place that turns a spoken or typed
 * place name into airport codes; unknown places must be clarified, never
 * guessed into a code.
 */
@Component
public final class AirportCatalogue {

    public record Place(String city, List<String> codes, List<String> aliases) {
    }

    public record Mention(Place place, int start, int end) {
        public List<String> codes() {
            return place.codes();
        }

        public boolean hasMultipleAirports() {
            return place.codes().size() > 1;
        }
    }

    private final List<Place> places;
    private final Map<String, Place> byCode;
    private final Map<String, Place> byAlias = new LinkedHashMap<>();

    public AirportCatalogue() {
        this(defaultPlaces());
    }

    public AirportCatalogue(List<Place> places) {
        this.places = List.copyOf(places);
        Map<String, Place> codes = new LinkedHashMap<>();
        for (Place place : this.places) {
            for (String code : place.codes()) {
                codes.put(normalise(code), place);
            }
            for (String alias : place.aliases()) {
                String key = normalise(alias);
                if (key.length() >= 3) {
                    byAlias.put(key, place);
                }
            }
        }
        this.byCode = Map.copyOf(codes);
    }

    public List<Mention> findMentions(String text) {
        if (text == null) {
            return List.of();
        }
        String value = normalise(text);
        List<RawMatch> matches = new ArrayList<>();
        collectCodeMatches(value, matches);
        List<Map.Entry<String, Place>> sortedAliases = byAlias.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Place>>comparingInt(e -> e.getKey().length()).reversed())
                .toList();
        for (Map.Entry<String, Place> entry : sortedAliases) {
            collectAliasMatches(value, entry.getKey(), entry.getValue(), matches);
        }
        Map<Integer, RawMatch> bestByStart = new LinkedHashMap<>();
        for (RawMatch match : matches) {
            RawMatch existing = bestByStart.get(match.start());
            if (existing == null || match.length() > existing.length()) {
                bestByStart.put(match.start(), match);
            }
        }
        List<RawMatch> ordered = bestByStart.values().stream()
                .sorted(Comparator.comparingInt(RawMatch::start))
                .toList();
        List<Mention> result = new ArrayList<>();
        int consumedUntil = -1;
        for (RawMatch match : ordered) {
            if (match.start() < consumedUntil) {
                continue;
            }
            boolean sameAsPrevious = !result.isEmpty()
                    && result.get(result.size() - 1).place().city().equals(match.place().city());
            if (sameAsPrevious) {
                consumedUntil = match.end();
                continue;
            }
            result.add(new Mention(match.place(), match.start(), match.end()));
            consumedUntil = match.end();
        }
        return List.copyOf(result);
    }

    public Place resolveCode(String code) {
        return code == null ? null : byCode.get(normalise(code));
    }

    private void collectCodeMatches(String value, List<RawMatch> matches) {
        for (String code : byCode.keySet()) {
            splitOnWord(value, code).forEach(index -> {
                if (index >= 0) {
                    matches.add(new RawMatch(byCode.get(code), index, index + code.length()));
                }
            });
        }
    }

    private void collectAliasMatches(String value, String alias, Place place, List<RawMatch> matches) {
        splitOnWord(value, alias).forEach(index -> {
            if (index >= 0) {
                matches.add(new RawMatch(place, index, index + alias.length()));
            }
        });
    }

    private static List<Integer> splitOnWord(String value, String token) {
        List<Integer> hits = new ArrayList<>();
        Pattern pattern = Pattern.compile("(?<![a-z0-9])" + Pattern.quote(token) + "(?![a-z0-9])");
        Matcher matcher = pattern.matcher(value);
        while (matcher.find()) {
            hits.add(matcher.start());
        }
        return hits;
    }

    private static String normalise(String value) {
        String nfd = Normalizer.normalize(value.trim().toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        return nfd.replaceAll("\\p{M}", "");
    }

    private record RawMatch(Place place, int start, int end) {
        int length() {
            return end - start;
        }
    }

    public static List<Place> defaultPlaces() {
        return List.of(
                new Place("Amsterdam", List.of("AMS"), List.of("amsterdam", "schiphol", "amsterdam airport schiphol")),
                new Place("Barcelona", List.of("BCN"), List.of("barcelona", "barcelona el prat")),
                new Place("Rome", List.of("FCO", "CIA"), List.of("rome", "roma", "fiumicino", "ciampino", "rome fiumicino", "rome ciampino")),
                new Place("London", List.of("LHR", "LGW", "LCY", "STN"), List.of("london", "heathrow", "gatwick", "london city", "stansted")),
                new Place("Paris", List.of("CDG", "ORY"), List.of("paris", "charles de gaulle", "orly")),
                new Place("New York", List.of("JFK", "EWR"), List.of("new york", "jfk", "newark")),
                new Place("Milan", List.of("MXP", "LIN"), List.of("milan", "milano", "malpensa", "linate")),
                new Place("Madrid", List.of("MAD"), List.of("madrid")),
                new Place("Lisbon", List.of("LIS"), List.of("lisbon", "lisboa")),
                new Place("Berlin", List.of("BER"), List.of("berlin")),
                new Place("Dublin", List.of("DUB"), List.of("dublin")),
                new Place("Frankfurt", List.of("FRA"), List.of("frankfurt")),
                new Place("Munich", List.of("MUC"), List.of("munich", "muenchen")),
                new Place("Geneva", List.of("GVA"), List.of("geneva", "geneve")));
    }
}
