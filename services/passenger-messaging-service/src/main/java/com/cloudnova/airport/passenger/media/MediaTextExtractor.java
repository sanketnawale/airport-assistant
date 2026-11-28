package com.cloudnova.airport.passenger.media;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.Month;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic extraction from OCR/ASR text. It intentionally refuses to
 * guess: missing or competing flight numbers/dates require a text follow-up.
 * Destination and natural-language time matching are future extension points.
 */
@Component
public class MediaTextExtractor {

    public enum Status {
        READY, NEEDS_FLIGHT, NEEDS_DATE, AMBIGUOUS_FLIGHT, AMBIGUOUS_DATE,
        OTHER_AIRPORT, NO_TEXT
    }

    public record Extraction(Status status, String flightNumber, LocalDate date,
                             String direction, String otherAirport,
                             int flightCandidates, int dateCandidates) {
    }

    private static final Pattern FLIGHT = Pattern.compile(
            "(?<![A-Z0-9])([A-Z]{3}|[A-Z]{2}|[A-Z][0-9]|[0-9][A-Z])[ \\-]?(\\d{1,4})([A-Z]?)(?![A-Z0-9])");
    private static final Pattern FLIGHT_KEYWORD = Pattern.compile(
            "(?:FLIGHT|FLT|VLUCHT)\\s*[:#\\-]?\\s*([A-Z]{3}|[A-Z]{2}|[A-Z][0-9]|[0-9][A-Z])[ \\-]?(\\d{1,4})([A-Z]?)");
    private static final Pattern ISO_DATE = Pattern.compile(
            "(?<!\\d)(20\\d{2})-(\\d{2})-(\\d{2})(?!\\d)");
    private static final Pattern MONTH_DATE = Pattern.compile(
            "(?<!\\d)(\\d{1,2})\\s?([A-Z]{3,9})\\s?[,\\- ]?\\s?(20\\d{2})(?!\\d)");
    private static final Pattern NUMERIC_DATE = Pattern.compile(
            "(?<!\\d)(\\d{1,2})[./-](\\d{1,2})[./-](20\\d{2})(?!\\d)");
    private static final Pattern AIRPORT_LABEL = Pattern.compile(
            "\\bAIRPORT\\s*(?:CODE)?\\s*[:\\-]?\\s*([A-Z]{3})\\b");
    private static final Pattern DEPARTURE = Pattern.compile(
            "\\b(DEPARTURE|DEPARTING|DEPART|DEP|VERTREK|BOARDING)\\b");
    private static final Pattern ARRIVAL = Pattern.compile(
            "\\b(ARRIVAL|ARRIVING|ARRIVE|ARR|AANKOMST|LANDING)\\b");
    private static final Set<String> NON_AIRLINE_PREFIXES = Set.of(
            "AM", "PM", "NO", "NR", "REF", "FLT", "GATE", "SEAT", "ROW", "TERM",
            "TIME", "DATE", "ZONE", "BOARD", "CLASS", "TOTAL", "PRICE", "VAT",
            "EUR", "USD", "GBP", "THE", "AND", "FOR", "FROM", "WITH", "OF", "ON",
            "IN", "BY", "JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG",
            "SEP", "OCT", "NOV", "DEC", "GMT", "UTC");
    private static final Map<String, Month> MONTHS = months();

    public Extraction extract(String text, String configuredAirportIata) {
        String value = text == null ? "" : text.toUpperCase(Locale.ROOT);
        if (value.isBlank()) {
            return new Extraction(Status.NO_TEXT, null, null, null, null, 0, 0);
        }

        Matcher airportMatcher = AIRPORT_LABEL.matcher(value);
        if (airportMatcher.find() && configuredAirportIata != null
                && !airportMatcher.group(1).equalsIgnoreCase(configuredAirportIata)) {
            return new Extraction(Status.OTHER_AIRPORT, null, null, null,
                    airportMatcher.group(1), 0, 0);
        }

        String direction = direction(value);
        Set<LocalDate> dates = dates(value);
        LocalDate onlyDate = dates.size() == 1 ? dates.iterator().next() : null;

        List<FlightCandidate> flights = flightCandidates(value, configuredAirportIata);
        if (flights.isEmpty()) {
            return new Extraction(Status.NEEDS_FLIGHT, null, onlyDate, direction, null,
                    0, dates.size());
        }
        List<FlightCandidate> top = highestScoring(flights);
        boolean unambiguous = top.size() == 1
                && (top.get(0).score() > 0 || flights.stream()
                .map(FlightCandidate::flightNumber).distinct().count() == 1);
        if (!unambiguous) {
            return new Extraction(Status.AMBIGUOUS_FLIGHT, null, onlyDate, direction, null,
                    (int) flights.stream().map(FlightCandidate::flightNumber).distinct().count(),
                    dates.size());
        }
        String flightNumber = top.get(0).flightNumber();

        if (dates.isEmpty()) {
            return new Extraction(Status.NEEDS_DATE, flightNumber, null, direction, null,
                    flights.size(), 0);
        }
        if (dates.size() > 1) {
            return new Extraction(Status.AMBIGUOUS_DATE, flightNumber, null, direction, null,
                    flights.size(), dates.size());
        }

        return new Extraction(Status.READY, flightNumber, onlyDate, direction, null,
                flights.size(), 1);
    }

    private List<FlightCandidate> flightCandidates(String text, String configuredAirportIata) {
        Map<String, FlightCandidate> byNumber = new LinkedHashMap<>();
        Matcher matcher = FLIGHT.matcher(text);
        while (matcher.find()) {
            String prefix = matcher.group(1);
            String number = matcher.group(2);
            String suffix = matcher.group(3);
            if (NON_AIRLINE_PREFIXES.contains(prefix)) {
                continue;
            }
            if (configuredAirportIata != null
                    && prefix.equalsIgnoreCase(configuredAirportIata)) {
                continue;
            }
            if (number.length() < 2 && prefix.chars().anyMatch(Character::isDigit)) {
                continue;
            }
            int numeric = Integer.parseInt(number);
            String flightNumber = prefix + number + suffix;
            String around = around(text, matcher.start(), matcher.end());
            int score = 0;
            if (around.contains("FLIGHT") || around.contains("FLT")
                    || around.contains("VLUCHT")) {
                score += 3;
            }
            if (around.contains("BOARDING") || around.contains("BOARD")) {
                score += 2;
            }
            if (around.contains("AIRLINE") || around.contains("MAATSCHAPPIJ")) {
                score += 1;
            }
            if (countOccurrences(text, flightNumber) > 1) {
                score += 1;
            }
            if (numeric >= 1900 && numeric <= 2100
                    && !around.contains("FLIGHT") && !around.contains("BOARDING")) {
                score -= 3;
            }
            FlightCandidate candidate = byNumber.get(flightNumber);
            if (candidate == null || score > candidate.score()) {
                byNumber.put(flightNumber, new FlightCandidate(flightNumber, score));
            }
        }
        Matcher keyword = FLIGHT_KEYWORD.matcher(text);
        while (keyword.find()) {
            String prefix = keyword.group(1);
            if (NON_AIRLINE_PREFIXES.contains(prefix)
                    || (configuredAirportIata != null
                    && prefix.equalsIgnoreCase(configuredAirportIata))) {
                continue;
            }
            String flightNumber = prefix + keyword.group(2) + keyword.group(3);
            FlightCandidate candidate = byNumber.get(flightNumber);
            if (candidate == null || candidate.score() < 6) {
                byNumber.put(flightNumber, new FlightCandidate(flightNumber, 6));
            }
        }
        return new ArrayList<>(byNumber.values());
    }

    private List<FlightCandidate> highestScoring(List<FlightCandidate> candidates) {
        int highest = candidates.stream().mapToInt(FlightCandidate::score).max().orElse(0);
        return candidates.stream().filter(c -> c.score() == highest).toList();
    }

    private Set<LocalDate> dates(String text) {
        Set<LocalDate> found = new LinkedHashSet<>();
        Matcher iso = ISO_DATE.matcher(text);
        while (iso.find()) {
            addDate(found, Integer.parseInt(iso.group(1)),
                    Integer.parseInt(iso.group(2)), Integer.parseInt(iso.group(3)));
        }
        Matcher month = MONTH_DATE.matcher(text);
        while (month.find()) {
            Month value = MONTHS.get(month.group(2));
            if (value != null) {
                addDate(found, Integer.parseInt(month.group(3)), value.getValue(),
                        Integer.parseInt(month.group(1)));
            }
        }
        Matcher numeric = NUMERIC_DATE.matcher(text);
        while (numeric.find()) {
            addDate(found, Integer.parseInt(numeric.group(3)),
                    Integer.parseInt(numeric.group(2)), Integer.parseInt(numeric.group(1)));
        }
        return found;
    }

    private void addDate(Set<LocalDate> found, int year, int month, int day) {
        try {
            found.add(LocalDate.of(year, month, day));
        } catch (RuntimeException ignored) {
            // OCR can produce impossible dates; they are not candidates.
        }
    }

    private String direction(String text) {
        boolean departure = DEPARTURE.matcher(text).find();
        boolean arrival = ARRIVAL.matcher(text).find();
        if (departure == arrival) {
            return null;
        }
        return departure ? "DEPARTURE" : "ARRIVAL";
    }

    private static String around(String text, int start, int end) {
        int from = Math.max(0, start - 40);
        int to = Math.min(text.length(), end + 40);
        return text.substring(from, to);
    }

    private static int countOccurrences(String text, String value) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(value, index)) >= 0) {
            count++;
            index += value.length();
        }
        return count;
    }

    private static Map<String, Month> months() {
        Map<String, Month> values = new LinkedHashMap<>();
        for (Month month : Month.values()) {
            values.put(month.name().substring(0, 3), month);
            values.put(month.name(), month);
        }
        return Map.copyOf(values);
    }

    private record FlightCandidate(String flightNumber, int score) {
    }
}
