package com.cloudnova.airport.flight.provider;

import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.EventTimestamps;
import com.cloudnova.airport.contracts.flight.FieldValue;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightEventKind;
import com.cloudnova.airport.contracts.flight.FlightStatus;
import com.cloudnova.airport.contracts.flight.FreshnessState;
import com.cloudnova.airport.contracts.flight.NormalisationIssue;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import com.cloudnova.airport.contracts.flight.OccurrenceIdentity;
import com.cloudnova.airport.contracts.flight.SnapshotType;
import com.cloudnova.airport.contracts.flight.TimeUtil;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Maps Schiphol Public Flight API v4 records to the canonical model.
 *
 * <p>Everything Schiphol-specific lives here: field names, status vocabulary,
 * route shape, codeshare shape and timestamp format. The canonical contract is
 * not extended for Schiphol-only concepts.</p>
 *
 * <p>Official references (verified 2026-11-16):
 * <ul>
 *   <li>flight fields: developer.schiphol.nl/apis/schiphol-public-flight-api-4-public-prd/versions/.../schemas/Flight</li>
 *   <li>statuses: .../docs/flight-statuses</li>
 * </ul>
 * Absent fields stay MISSING; explicit nulls stay CLEARED; unparsable values
 * are INVALID. No value is invented.</p>
 */
final class SchipholFlightMapper {

    static final String AIRPORT_IATA = "AMS";
    static final String AIRPORT_ICAO = "EHAM";
    static final String TIMEZONE = "Europe/Amsterdam";

    private static final ZoneId ZONE = ZoneId.of(TIMEZONE);

    /**
     * Arrival status precedence, most progressed first. SCH is the starting
     * state; TOM means the expected date moved to tomorrow.
     */
    private static final List<String> ARRIVAL_PRECEDENCE =
            List.of("DIV", "CNX", "ARR", "FIB", "LND", "FIR", "EXP", "AIR", "TOM", "SCH");

    /**
     * Departure status precedence, most progressed first. GCH (gate change) is
     * deliberately absent: the canonical model has no gate-change state, so it
     * maps to UNKNOWN instead of silently downgrading the stored status.
     */
    private static final List<String> DEPARTURE_PRECEDENCE =
            List.of("CNX", "DEP", "GTD", "GCL", "BRD", "GTO", "DEL", "WIL", "TOM", "SCH");

    private static final Map<String, FlightStatus> ARRIVAL_STATUSES = Map.ofEntries(
            Map.entry("SCH", FlightStatus.SCHEDULED),
            Map.entry("AIR", FlightStatus.EN_ROUTE),
            Map.entry("EXP", FlightStatus.EN_ROUTE),
            Map.entry("FIR", FlightStatus.EN_ROUTE),
            Map.entry("LND", FlightStatus.LANDED),
            Map.entry("FIB", FlightStatus.LANDED),
            Map.entry("ARR", FlightStatus.ARRIVED),
            Map.entry("DIV", FlightStatus.DIVERTED),
            Map.entry("CNX", FlightStatus.CANCELLED),
            Map.entry("TOM", FlightStatus.DELAYED));

    private static final Map<String, FlightStatus> DEPARTURE_STATUSES = Map.ofEntries(
            Map.entry("SCH", FlightStatus.SCHEDULED),
            Map.entry("DEL", FlightStatus.DELAYED),
            Map.entry("WIL", FlightStatus.SCHEDULED),
            Map.entry("GTO", FlightStatus.BOARDING),
            Map.entry("BRD", FlightStatus.BOARDING),
            Map.entry("GCL", FlightStatus.BOARDING),
            Map.entry("GTD", FlightStatus.GATE_CLOSED),
            Map.entry("DEP", FlightStatus.DEPARTED),
            Map.entry("CNX", FlightStatus.CANCELLED),
            Map.entry("TOM", FlightStatus.DELAYED));

    private SchipholFlightMapper() {
    }

    static NormalisationResult map(JsonNode record, String tenantId, Instant retrievedAt) {
        List<NormalisationIssue> issues = new ArrayList<>();
        if (record == null || !record.isObject()) {
            issues.add(new NormalisationIssue("record", NormalisationIssue.IssueType.INVALID,
                    "expected a JSON object"));
            return new NormalisationResult(null, SnapshotType.FULL, List.copyOf(issues));
        }

        FieldValue<String> id = text(record, "id", issues);
        FieldValue<String> flightName = text(record, "flightName", issues);
        FieldValue<String> mainFlight = text(record, "mainFlight", issues);
        FieldValue<String> prefixIata = text(record, "prefixIATA", issues);
        FieldValue<String> prefixIcao = text(record, "prefixICAO", issues);
        FieldValue<String> flightNumber = text(record, "flightNumber", issues);
        FieldValue<String> directionRaw = text(record, "flightDirection", issues);

        Optional<FlightDirection> direction = directionRaw.isPresent()
                ? direction(directionRaw.valueOrNull()) : Optional.empty();
        if (id.state() != FieldValue.State.PRESENT) {
            issues.add(new NormalisationIssue("id", issueType(id), "record cannot be identified"));
        }
        if (direction.isEmpty()) {
            issues.add(new NormalisationIssue("flightDirection", issueType(directionRaw),
                    "expected A (arrival) or D (departure)"));
        }

        String operatingFlightNumber = operatingFlightNumber(mainFlight, flightName, prefixIata, flightNumber);
        if (operatingFlightNumber == null) {
            issues.add(new NormalisationIssue("mainFlight", NormalisationIssue.IssueType.MISSING,
                    "no operating flight name"));
        }

        FieldValue<Instant> scheduleDateTime = instant(record, "scheduleDateTime", issues);
        FieldValue<Instant> scheduled = scheduledInstant(record, scheduleDateTime, issues);
        FieldValue<String> scheduleDate = text(record, "scheduleDate", issues);
        String occurrenceDate = occurrenceDate(scheduleDate, scheduled, issues);

        if (id.state() != FieldValue.State.PRESENT
                || direction.isEmpty()
                || operatingFlightNumber == null
                || occurrenceDate == null) {
            return new NormalisationResult(null, SnapshotType.FULL, List.copyOf(issues));
        }

        FlightDirection dir = direction.orElseThrow();
        OccurrenceIdentity identity = new OccurrenceIdentity(
                tenantId, SchipholFlightProvider.PROVIDER_ID, operatingFlightNumber,
                occurrenceDate, AIRPORT_IATA);

        FieldValue<String> statusRaw = rawStates(record, issues);
        FlightStatus status = mapStatus(statusRaw, dir, issues);

        EventTimestamps times = times(record, dir, scheduled, issues);

        String origin = null;
        String destination = null;
        FieldValue<List<String>> route = strings(record, "route.destinations", issues);
        if (route.isPresent() && !route.valueOrNull().isEmpty()) {
            List<String> destinations = route.valueOrNull();
            origin = iata(destinations.get(0), "route.destinations", issues);
            destination = iata(destinations.get(destinations.size() - 1), "route.destinations", issues);
        }

        FieldValue<String> baggageBelt = joinedBelts(record, issues);

        CanonicalFlightOccurrence occurrence = new CanonicalFlightOccurrence(
                tenantId,
                identity,
                id.valueOrNull(),
                new CanonicalFlightOccurrence.Airline(
                        prefixIata.valueOrNull(),
                        prefixIcao.valueOrNull(),
                        operatingFlightNumber),
                codeshares(record, operatingFlightNumber, issues),
                dir,
                AIRPORT_IATA,
                AIRPORT_ICAO,
                presentOrMissing(origin),
                presentOrMissing(destination),
                FieldValue.missing(),
                FieldValue.missing(),
                TIMEZONE,
                times,
                text(record, "terminal", issues),
                text(record, "gate", issues),
                FieldValue.missing(),
                baggageBelt,
                status,
                statusRaw,
                instant(record, "lastUpdatedAt", issues),
                retrievedAt,
                FreshnessState.UNKNOWN);

        return new NormalisationResult(occurrence, SnapshotType.FULL, List.copyOf(issues));
    }

    private static EventTimestamps times(JsonNode record, FlightDirection dir,
                                         FieldValue<Instant> scheduled,
                                         List<NormalisationIssue> issues) {
        EventTimestamps times = new EventTimestamps();
        if (dir == FlightDirection.DEPARTURE) {
            FieldValue<Instant> estimated = instant(record, "publicEstimatedOffBlockTime", issues);
            FieldValue<Instant> actual = instant(record, "actualOffBlockTime", issues);
            putIfAny(times, FlightEventKind.OFFBLOCK, scheduled, estimated, actual);

            FieldValue<Instant> boarding = instant(record, "expectedTimeBoarding", issues);
            if (boarding.state() != FieldValue.State.MISSING) {
                times.put(FlightEventKind.BOARDING_START, new EventTimestamps.EventTime(
                        FieldValue.missing(), boarding, FieldValue.missing()));
            }
        } else {
            FieldValue<Instant> estimated = instant(record, "estimatedLandingTime", issues);
            FieldValue<Instant> actual = instant(record, "actualLandingTime", issues);
            putIfAny(times, FlightEventKind.LANDING, scheduled, estimated, actual);

            FieldValue<Instant> onBelt = instant(record, "expectedTimeOnBelt", issues);
            if (onBelt.state() != FieldValue.State.MISSING) {
                times.put(FlightEventKind.BAGGAGE_READY, new EventTimestamps.EventTime(
                        FieldValue.missing(), onBelt, FieldValue.missing()));
            }
        }
        return times;
    }

    private static void putIfAny(EventTimestamps times, FlightEventKind kind,
                                 FieldValue<Instant> scheduled, FieldValue<Instant> estimated,
                                 FieldValue<Instant> actual) {
        if (scheduled.state() != FieldValue.State.MISSING
                || estimated.state() != FieldValue.State.MISSING
                || actual.state() != FieldValue.State.MISSING) {
            times.put(kind, new EventTimestamps.EventTime(scheduled, estimated, actual));
        }
    }

    /**
     * SCH plus scheduleTime is used when scheduleDateTime is absent. Both are
     * published fields; composing them is parsing, not inventing a time.
     */
    private static FieldValue<Instant> scheduledInstant(JsonNode record,
                                                        FieldValue<Instant> scheduleDateTime,
                                                        List<NormalisationIssue> issues) {
        if (scheduleDateTime.state() != FieldValue.State.MISSING) {
            return scheduleDateTime;
        }
        FieldValue<String> date = text(record, "scheduleDate", issues);
        FieldValue<String> time = text(record, "scheduleTime", issues);
        if (!date.isPresent() || !time.isPresent()) {
            return FieldValue.missing();
        }
        try {
            LocalDate localDate = LocalDate.parse(date.valueOrNull());
            LocalTime localTime = LocalTime.parse(time.valueOrNull());
            return FieldValue.present(LocalDateTime.of(localDate, localTime).atZone(ZONE).toInstant());
        } catch (DateTimeParseException e) {
            issues.add(new NormalisationIssue("scheduleDate/scheduleTime",
                    NormalisationIssue.IssueType.INVALID, "unparsable schedule date/time"));
            return FieldValue.invalid("unparsable schedule date/time");
        }
    }

    private static String occurrenceDate(FieldValue<String> scheduleDate,
                                         FieldValue<Instant> scheduled,
                                         List<NormalisationIssue> issues) {
        if (scheduleDate.isPresent() && scheduleDate.valueOrNull().matches("\\d{4}-\\d{2}-\\d{2}")) {
            return scheduleDate.valueOrNull();
        }
        if (scheduleDate.state() == FieldValue.State.PRESENT) {
            issues.add(new NormalisationIssue("scheduleDate",
                    NormalisationIssue.IssueType.INVALID, "expected yyyy-MM-dd"));
        }
        if (scheduled.isPresent()) {
            return TimeUtil.localDate(scheduled.valueOrNull(), TIMEZONE).toString();
        }
        issues.add(new NormalisationIssue("scheduleDate",
                NormalisationIssue.IssueType.MISSING, "cannot determine occurrence date"));
        return null;
    }

    private static String operatingFlightNumber(FieldValue<String> mainFlight,
                                                FieldValue<String> flightName,
                                                FieldValue<String> prefixIata,
                                                FieldValue<String> flightNumber) {
        if (mainFlight.isPresent()) {
            return normaliseFlightName(mainFlight.valueOrNull());
        }
        if (flightName.isPresent()) {
            return normaliseFlightName(flightName.valueOrNull());
        }
        if (prefixIata.isPresent() && flightNumber.isPresent()) {
            return normaliseFlightName(prefixIata.valueOrNull() + flightNumber.valueOrNull());
        }
        return null;
    }

    private static Optional<FlightDirection> direction(String raw) {
        return switch (raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT)) {
            case "A", "ARRIVAL", "ARR" -> Optional.of(FlightDirection.ARRIVAL);
            case "D", "DEPARTURE", "DEP" -> Optional.of(FlightDirection.DEPARTURE);
            default -> Optional.empty();
        };
    }

    private static FieldValue<String> rawStates(JsonNode record, List<NormalisationIssue> issues) {
        FieldValue<List<String>> states = strings(record, "publicFlightState.flightStates", issues);
        if (states.state() == FieldValue.State.MISSING) {
            issues.add(new NormalisationIssue("publicFlightState.flightStates",
                    NormalisationIssue.IssueType.MISSING, "status field absent"));
            return FieldValue.missing();
        }
        if (states.state() == FieldValue.State.CLEARED) {
            issues.add(new NormalisationIssue("publicFlightState.flightStates",
                    NormalisationIssue.IssueType.MISSING, "status explicitly cleared by source"));
            return FieldValue.cleared();
        }
        if (states.state() == FieldValue.State.INVALID) {
            return FieldValue.invalid(states.invalidReason());
        }
        if (states.valueOrNull().isEmpty()) {
            issues.add(new NormalisationIssue("publicFlightState.flightStates",
                    NormalisationIssue.IssueType.MISSING, "status list is empty"));
            return FieldValue.missing();
        }
        return FieldValue.present(String.join(",", states.valueOrNull()));
    }

    private static FlightStatus mapStatus(FieldValue<String> sourceStatus, FlightDirection dir,
                                         List<NormalisationIssue> issues) {
        if (!sourceStatus.isPresent()) {
            return FlightStatus.UNKNOWN;
        }
        List<String> codes = List.of(sourceStatus.valueOrNull().toUpperCase(Locale.ROOT).split(","));
        Map<String, FlightStatus> table = dir == FlightDirection.ARRIVAL
                ? ARRIVAL_STATUSES : DEPARTURE_STATUSES;
        List<String> precedence = dir == FlightDirection.ARRIVAL
                ? ARRIVAL_PRECEDENCE : DEPARTURE_PRECEDENCE;

        for (String code : codes) {
            if (!table.containsKey(code)) {
                issues.add(new NormalisationIssue("publicFlightState.flightStates",
                        NormalisationIssue.IssueType.UNKNOWN_STATUS,
                        "no canonical equivalent for Schiphol status '" + code + "'"));
            }
        }
        for (String candidate : precedence) {
            if (codes.contains(candidate)) {
                return table.get(candidate);
            }
        }
        return FlightStatus.UNKNOWN;
    }

    private static List<CanonicalFlightOccurrence.Airline> codeshares(
            JsonNode record, String operatingFlightNumber, List<NormalisationIssue> issues) {
        FieldValue<List<String>> codeshares = strings(record, "codeshares.codeshares", issues);
        if (!codeshares.isPresent()) {
            return List.of();
        }
        Map<String, CanonicalFlightOccurrence.Airline> result = new LinkedHashMap<>();
        for (String raw : codeshares.valueOrNull()) {
            String name = normaliseFlightName(raw);
            if (name.isBlank() || name.equals(operatingFlightNumber)) {
                continue;
            }
            String airline = airlinePrefix(name);
            if (airline == null) {
                issues.add(new NormalisationIssue("codeshares.codeshares",
                        NormalisationIssue.IssueType.INVALID,
                        "codeshare without an airline prefix"));
                continue;
            }
            result.putIfAbsent(name,
                    new CanonicalFlightOccurrence.Airline(airline, null, name));
        }
        return List.copyOf(result.values());
    }

    private static FieldValue<String> joinedBelts(JsonNode record, List<NormalisationIssue> issues) {
        FieldValue<List<String>> belts = strings(record, "baggageClaim.belts", issues);
        return switch (belts.state()) {
            case MISSING -> FieldValue.missing();
            case CLEARED -> FieldValue.cleared();
            case INVALID -> FieldValue.invalid(belts.invalidReason());
            case PRESENT -> belts.valueOrNull().isEmpty()
                    ? FieldValue.missing()
                    : FieldValue.present(String.join(",", belts.valueOrNull()));
        };
    }

    private static FieldValue<List<String>> strings(JsonNode record, String path,
                                                    List<NormalisationIssue> issues) {
        JsonNode node = resolve(record, path);
        if (node.isMissingNode()) {
            return FieldValue.missing();
        }
        if (node.isNull()) {
            return FieldValue.cleared();
        }
        if (!node.isArray()) {
            issues.add(new NormalisationIssue(path, NormalisationIssue.IssueType.INVALID,
                    "expected an array"));
            return FieldValue.invalid("expected an array");
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isString()) {
                issues.add(new NormalisationIssue(path, NormalisationIssue.IssueType.INVALID,
                        "array item is not a string"));
                continue;
            }
            String value = item.asString().trim();
            if (!value.isEmpty()) {
                values.add(value);
            }
        }
        if (values.isEmpty() && !node.isEmpty()) {
            return FieldValue.invalid("array has no usable strings");
        }
        return FieldValue.present(List.copyOf(values));
    }

    private static FieldValue<String> text(JsonNode record, String path,
                                           List<NormalisationIssue> issues) {
        JsonNode node = resolve(record, path);
        if (node.isMissingNode()) {
            return FieldValue.missing();
        }
        if (node.isNull()) {
            return FieldValue.cleared();
        }
        if (!node.isString() && !node.isNumber()) {
            issues.add(new NormalisationIssue(path, NormalisationIssue.IssueType.INVALID,
                    "expected a string or number"));
            return FieldValue.invalid("expected a string or number");
        }
        String value = node.asString().trim();
        if (value.isEmpty()) {
            issues.add(new NormalisationIssue(path, NormalisationIssue.IssueType.INVALID,
                    "empty string"));
            return FieldValue.invalid("empty string");
        }
        return FieldValue.present(value);
    }

    private static FieldValue<Instant> instant(JsonNode record, String path,
                                               List<NormalisationIssue> issues) {
        JsonNode node = resolve(record, path);
        if (node.isMissingNode()) {
            return FieldValue.missing();
        }
        if (node.isNull()) {
            return FieldValue.cleared();
        }
        if (!node.isString()) {
            issues.add(new NormalisationIssue(path, NormalisationIssue.IssueType.INVALID,
                    "expected a timestamp string"));
            return FieldValue.invalid("expected a timestamp string");
        }
        String raw = node.asString().trim();
        if (raw.isEmpty()) {
            issues.add(new NormalisationIssue(path, NormalisationIssue.IssueType.INVALID,
                    "empty timestamp"));
            return FieldValue.invalid("empty timestamp");
        }
        try {
            return FieldValue.present(parseTimestamp(raw));
        } catch (DateTimeParseException e) {
            issues.add(new NormalisationIssue(path, NormalisationIssue.IssueType.INVALID,
                    "unparsable timestamp"));
            return FieldValue.invalid("unparsable timestamp");
        }
    }

    private static Instant parseTimestamp(String raw) {
        try {
            return ZonedDateTime.parse(raw).toInstant();
        } catch (DateTimeParseException ignored) {
            // try the next documented/defensive form
        }
        try {
            return OffsetDateTime.parse(raw).toInstant();
        } catch (DateTimeParseException ignored) {
            // try the next form
        }
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException ignored) {
            // try the next form
        }
        return LocalDateTime.parse(raw).atZone(ZONE).toInstant();
    }

    private static JsonNode resolve(JsonNode record, String path) {
        if (record == null) {
            return MissingNode.getInstance();
        }
        JsonNode current = record;
        for (String segment : path.split("\\.")) {
            current = current.path(segment);
            if (current.isMissingNode()) {
                return current;
            }
        }
        return current;
    }

    private static NormalisationIssue.IssueType issueType(FieldValue<?> value) {
        return value.state() == FieldValue.State.MISSING
                ? NormalisationIssue.IssueType.MISSING
                : NormalisationIssue.IssueType.INVALID;
    }

    private static FieldValue<String> presentOrMissing(String value) {
        return value == null || value.isBlank() ? FieldValue.missing() : FieldValue.present(value);
    }

    private static String iata(String raw, String path, List<NormalisationIssue> issues) {
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (value.matches("[A-Z]{3}")) {
            return value;
        }
        issues.add(new NormalisationIssue(path, NormalisationIssue.IssueType.INVALID,
                "route entry is not a 3-letter IATA code"));
        return null;
    }

    private static String normaliseFlightName(String raw) {
        return raw == null ? "" : raw.replace(" ", "").toUpperCase(Locale.ROOT);
    }

    private static String airlinePrefix(String flightName) {
        int index = 0;
        while (index < flightName.length() && Character.isLetter(flightName.charAt(index))) {
            index++;
        }
        if (index < 2 || index > 3 || index == flightName.length()) {
            return null;
        }
        return flightName.substring(0, index);
    }
}
