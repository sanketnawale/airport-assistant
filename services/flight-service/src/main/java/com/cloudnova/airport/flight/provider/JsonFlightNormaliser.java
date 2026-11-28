package com.cloudnova.airport.flight.provider;

import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.EventTimestamps;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightEventKind;
import com.cloudnova.airport.contracts.flight.FlightStatus;
import com.cloudnova.airport.contracts.flight.FieldValue;
import com.cloudnova.airport.contracts.flight.FreshnessState;
import com.cloudnova.airport.contracts.flight.MappingSpec;
import com.cloudnova.airport.contracts.flight.NormalisationIssue;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import com.cloudnova.airport.contracts.flight.OccurrenceIdentity;
import com.cloudnova.airport.contracts.flight.SnapshotType;
import com.cloudnova.airport.contracts.flight.TimeUtil;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence.Airline;

/**
 * Maps one JSON source record into a {@link NormalisationResult}.
 *
 * <p>Declarative only: field aliases, direction tokens and a status table.
 * Unknown statuses, missing fields, invalid timestamps and explicitly cleared
 * values are represented distinctly - nothing is invented. Configuration is
 * data; it is never executed as code.</p>
 */
final class JsonFlightNormaliser {

    static final Map<String, String> DEFAULT_ALIASES = Map.ofEntries(
            Map.entry("providerFlightId", "id"),
            Map.entry("operatingFlightNumber", "flightNumber"),
            Map.entry("operatingAirlineIata", "airlineIata"),
            Map.entry("operatingAirlineIcao", "airlineIcao"),
            Map.entry("direction", "direction"),
            Map.entry("originIata", "originIata"),
            Map.entry("originIcao", "originIcao"),
            Map.entry("destinationIata", "destinationIata"),
            Map.entry("destinationIcao", "destinationIcao"),
            Map.entry("terminal", "terminal"),
            Map.entry("gate", "gate"),
            Map.entry("checkInArea", "checkInArea"),
            Map.entry("baggageBelt", "baggageBelt"),
            Map.entry("sourceStatus", "status"),
            Map.entry("sourceUpdatedAt", "sourceUpdatedAt"),
            Map.entry("codeshares", "codeshares"),
            Map.entry("event.CHECKIN_OPEN.scheduled", "scheduledCheckinOpen"),
            Map.entry("event.CHECKIN_OPEN.estimated", "estimatedCheckinOpen"),
            Map.entry("event.BOARDING_START.scheduled", "scheduledBoarding"),
            Map.entry("event.BOARDING_START.estimated", "estimatedBoarding"),
            Map.entry("event.BOARDING_START.actual", "actualBoarding"),
            Map.entry("event.OFFBLOCK.scheduled", "scheduledOffblock"),
            Map.entry("event.OFFBLOCK.estimated", "estimatedOffblock"),
            Map.entry("event.OFFBLOCK.actual", "actualOffblock"),
            Map.entry("event.TAKEOFF.scheduled", "scheduledTakeoff"),
            Map.entry("event.TAKEOFF.estimated", "estimatedTakeoff"),
            Map.entry("event.TAKEOFF.actual", "actualTakeoff"),
            Map.entry("event.LANDING.scheduled", "scheduledLanding"),
            Map.entry("event.LANDING.estimated", "estimatedLanding"),
            Map.entry("event.LANDING.actual", "actualLanding"),
            Map.entry("event.GATE_ARRIVAL.scheduled", "scheduledGateArrival"),
            Map.entry("event.GATE_ARRIVAL.estimated", "estimatedGateArrival"),
            Map.entry("event.GATE_ARRIVAL.actual", "actualGateArrival"),
            Map.entry("event.BAGGAGE_READY.scheduled", "scheduledBaggageReady"),
            Map.entry("event.BAGGAGE_READY.estimated", "estimatedBaggageReady"),
            Map.entry("event.BAGGAGE_READY.actual", "actualBaggageReady"));

    private final MappingSpec spec;

    JsonFlightNormaliser(MappingSpec spec) {
        this.spec = spec;
    }

    SnapshotType snapshotType() {
        return spec.partialUpdates() ? SnapshotType.PARTIAL : SnapshotType.FULL;
    }

    /**
     * @param retrievedAt infrastructure-provided retrieval time
     * @return result; the occurrence is null when the record cannot be
     * identified (missing providerFlightId/flight number/direction)
     */
    NormalisationResult normalise(JsonNode record, Instant retrievedAt) {
        List<NormalisationIssue> issues = new ArrayList<>();

        FieldValue<String> providerFlightId = stringField(record, "providerFlightId", issues);
        FieldValue<String> flightNumber = stringField(record, "operatingFlightNumber", issues);
        FieldValue<String> directionRaw = stringField(record, "direction", issues);
        Optional<FlightDirection> direction = directionRaw.state() == FieldValue.State.PRESENT
                ? mapDirection(directionRaw.valueOrNull()) : Optional.empty();

        if (providerFlightId.state() != FieldValue.State.PRESENT) {
            issues.add(new NormalisationIssue("providerFlightId",
                    providerFlightId.state() == FieldValue.State.MISSING
                            ? NormalisationIssue.IssueType.MISSING
                            : NormalisationIssue.IssueType.INVALID,
                    "record cannot be identified"));
        }
        if (flightNumber.state() != FieldValue.State.PRESENT) {
            issues.add(new NormalisationIssue("operatingFlightNumber",
                    flightNumber.state() == FieldValue.State.MISSING
                            ? NormalisationIssue.IssueType.MISSING
                            : NormalisationIssue.IssueType.INVALID,
                    "record cannot be identified"));
        }
        if (direction.isEmpty()) {
            issues.add(new NormalisationIssue("direction",
                    directionRaw.state() == FieldValue.State.MISSING
                            ? NormalisationIssue.IssueType.MISSING
                            : NormalisationIssue.IssueType.INVALID,
                    "cannot determine arrival/departure"));
        }
        if (providerFlightId.state() != FieldValue.State.PRESENT
                || flightNumber.state() != FieldValue.State.PRESENT
                || direction.isEmpty()) {
            return new NormalisationResult(null, snapshotType(), List.copyOf(issues));
        }

        FlightDirection dir = direction.orElseThrow();
        String operatingFlightNumber = normaliseFlightNumber(flightNumber.valueOrNull());
        FieldValue<Instant> occurrenceDateEvent = instantField(record,
                dir == FlightDirection.DEPARTURE ? "event.OFFBLOCK.scheduled" : "event.LANDING.scheduled",
                issues);
        String scheduledDate;
        if (occurrenceDateEvent.state() == FieldValue.State.PRESENT) {
            scheduledDate = TimeUtil.localDate(occurrenceDateEvent.valueOrNull(), spec.timezone()).toString();
        } else {
            FieldValue<String> explicit = stringField(record, "scheduledDate", issues);
            if (explicit.state() == FieldValue.State.PRESENT
                    && explicit.valueOrNull().matches("\\d{4}-\\d{2}-\\d{2}")) {
                scheduledDate = explicit.valueOrNull();
            } else {
                issues.add(new NormalisationIssue("scheduledDate",
                        NormalisationIssue.IssueType.INVALID,
                        "cannot determine occurrence date"));
                return new NormalisationResult(null, snapshotType(), List.copyOf(issues));
            }
        }

        OccurrenceIdentity identity = new OccurrenceIdentity(
                spec.tenantId(), spec.providerId(), operatingFlightNumber, scheduledDate,
                spec.airportIata());

        Map<FlightEventKind, EventTimestamps.EventTime> times = readTimes(record, issues);
        FieldValue<String> sourceStatus = stringField(record, "sourceStatus", issues);
        FlightStatus status = mapStatus(sourceStatus, issues);

        EventTimestamps ts = new EventTimestamps();
        times.forEach(ts::put);

        CanonicalFlightOccurrence occurrence = new CanonicalFlightOccurrence(
                spec.tenantId(),
                identity,
                providerFlightId.valueOrNull(),
                new Airline(
                        stringField(record, "operatingAirlineIata", issues).valueOrNull(),
                        stringField(record, "operatingAirlineIcao", issues).valueOrNull(),
                        operatingFlightNumber),
                readCodeshares(record, issues),
                dir,
                spec.airportIata(),
                spec.airportIcao(),
                stringField(record, "originIata", issues),
                stringField(record, "destinationIata", issues),
                stringField(record, "originIcao", issues),
                stringField(record, "destinationIcao", issues),
                spec.timezone(),
                ts,
                stringField(record, "terminal", issues),
                stringField(record, "gate", issues),
                stringField(record, "checkInArea", issues),
                stringField(record, "baggageBelt", issues),
                status,
                sourceStatus,
                instantField(record, "sourceUpdatedAt", issues),
                retrievedAt,
                FreshnessState.UNKNOWN);

        return new NormalisationResult(occurrence, snapshotType(), List.copyOf(issues));
    }

    /** Canonical status; UNKNOWN when missing, cleared or unmapped (issue tells which). */
    private FlightStatus mapStatus(FieldValue<String> sourceStatus, List<NormalisationIssue> issues) {
        switch (sourceStatus.state()) {
            case MISSING -> issues.add(new NormalisationIssue("sourceStatus",
                    NormalisationIssue.IssueType.MISSING, "status field absent"));
            case CLEARED -> issues.add(new NormalisationIssue("sourceStatus",
                    NormalisationIssue.IssueType.MISSING, "status explicitly cleared by source"));
            case INVALID -> issues.add(new NormalisationIssue("sourceStatus",
                    NormalisationIssue.IssueType.INVALID, sourceStatus.invalidReason()));
            case PRESENT -> {
                FlightStatus mapped = spec.mapStatus(sourceStatus.valueOrNull());
                if (mapped == null) {
                    issues.add(new NormalisationIssue("sourceStatus",
                            NormalisationIssue.IssueType.UNKNOWN_STATUS,
                            "no configured mapping for source status"));
                    return FlightStatus.UNKNOWN;
                }
                return mapped;
            }
        }
        return FlightStatus.UNKNOWN;
    }

    private Map<FlightEventKind, EventTimestamps.EventTime> readTimes(
            JsonNode record, List<NormalisationIssue> issues) {
        Map<FlightEventKind, EventTimestamps.EventTime> result = new LinkedHashMap<>();
        for (FlightEventKind kind : FlightEventKind.values()) {
            List<FieldValue<Instant>> values = new ArrayList<>();
            boolean any = false;
            for (String variant : List.of("scheduled", "estimated", "actual")) {
                FieldValue<Instant> v = instantField(record, "event." + kind.name() + "." + variant, issues);
                values.add(v);
                any = any || v.state() != FieldValue.State.MISSING;
            }
            if (any) {
                result.put(kind, new EventTimestamps.EventTime(values.get(0), values.get(1), values.get(2)));
            }
        }
        return result;
    }

    /**
     * Timestamps accept:
     * - ISO local date-times, interpreted in the airport timezone,
     * - ISO instants (with Z or offset),
     * - numeric epochs (seconds when below 10^12, otherwise millis).
     */
    private FieldValue<Instant> instantField(JsonNode record, String canonicalKey,
                                             List<NormalisationIssue> issues) {
        String key = spec.alias(canonicalKey, DEFAULT_ALIASES.getOrDefault(canonicalKey, canonicalKey));
        JsonNode node = resolve(record, key);
        if (node.isMissingNode()) {
            return FieldValue.missing();
        }
        if (node.isNull()) {
            return FieldValue.cleared();
        }
        if (node.isNumber()) {
            long v = node.asLong();
            return FieldValue.present(v < 1_000_000_000_000L
                    ? Instant.ofEpochSecond(v) : Instant.ofEpochMilli(v));
        }
        if (node.isString()) {
            String raw = node.asString().trim();
            if (raw.isEmpty()) {
                issues.add(new NormalisationIssue(key, NormalisationIssue.IssueType.INVALID, "empty timestamp"));
                return FieldValue.invalid("empty timestamp");
            }
            if (raw.endsWith("Z") || raw.matches(".*[+-]\\d{2}:?\\d{2}$")) {
                try {
                    return FieldValue.present(Instant.parse(raw));
                } catch (DateTimeParseException e) {
                    // fall through to invalid
                }
            } else {
                try {
                    LocalDateTime local = LocalDateTime.parse(raw);
                    return FieldValue.present(local.atZone(ZoneId.of(spec.timezone())).toInstant());
                } catch (DateTimeParseException e) {
                    // fall through to invalid
                }
            }
            issues.add(new NormalisationIssue(key, NormalisationIssue.IssueType.INVALID, "unparsable timestamp"));
            return FieldValue.invalid("unparsable timestamp");
        }
        issues.add(new NormalisationIssue(key, NormalisationIssue.IssueType.INVALID, "unexpected type"));
        return FieldValue.invalid("unexpected type");
    }

    private FieldValue<String> stringField(JsonNode record, String canonicalKey,
                                           List<NormalisationIssue> issues) {
        String key = spec.alias(canonicalKey, DEFAULT_ALIASES.getOrDefault(canonicalKey, canonicalKey));
        JsonNode node = resolve(record, key);
        if (node.isMissingNode()) {
            return FieldValue.missing();
        }
        if (node.isNull()) {
            return FieldValue.cleared();
        }
        if (!node.isString() && !node.isNumber()) {
            issues.add(new NormalisationIssue(key, NormalisationIssue.IssueType.INVALID, "expected string"));
            return FieldValue.invalid("expected string");
        }
        String value = node.asString().trim();
        if (value.isEmpty()) {
            issues.add(new NormalisationIssue(key, NormalisationIssue.IssueType.INVALID, "empty string"));
            return FieldValue.invalid("empty string");
        }
        return FieldValue.present(value);
    }

    /**
     * Alias resolution:
     * - "a.b" walks nested objects (declarative path, not an expression),
     * - "a.b+c.d" concatenates resolved string values (fixed, documented
     *   semantics for composite identifiers such as carrier.iata+num).
     * No scripts or arbitrary expressions are evaluated.
     */
    private JsonNode resolve(JsonNode record, String alias) {
        if (!alias.contains(".") && !alias.contains("+")) {
            return record.path(alias);
        }
        if (alias.contains("+")) {
            StringBuilder sb = new StringBuilder();
            for (String part : alias.split("\\+")) {
                JsonNode resolved = resolve(record, part.trim());
                if (resolved.isMissingNode() || resolved.isNull()) {
                    return tools.jackson.databind.node.MissingNode.getInstance();
                }
                sb.append(resolved.asString());
            }
            return tools.jackson.databind.node.StringNode.valueOf(sb.toString());
        }
        JsonNode current = record;
        for (String segment : alias.split("\\.")) {
            current = current.path(segment);
            if (current.isMissingNode()) {
                return current;
            }
        }
        return current;
    }

    private List<Airline> readCodeshares(JsonNode record, List<NormalisationIssue> issues) {
        String key = spec.alias("codeshares", "codeshares");
        JsonNode node = resolve(record, key);
        if (node.isMissingNode() || node.isNull() || !node.isArray()) {
            return List.of();
        }
        List<Airline> out = new ArrayList<>();
        for (JsonNode cs : node) {
            String flightNo = cs.path("flightNumber").asString(null);
            if (flightNo != null && !flightNo.isBlank()) {
                out.add(new Airline(cs.path("airlineIata").asString(null),
                        cs.path("airlineIcao").asString(null),
                        normaliseFlightNumber(flightNo)));
            } else {
                issues.add(new NormalisationIssue(key, NormalisationIssue.IssueType.INVALID,
                        "codeshare without flight number"));
            }
        }
        return out;
    }

    private Optional<FlightDirection> mapDirection(String raw) {
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        String dep = spec.departureToken().toUpperCase(Locale.ROOT);
        String arr = spec.arrivalToken().toUpperCase(Locale.ROOT);
        if (norm.equals(dep) || norm.startsWith(dep) || norm.equals("DEPARTURE") || norm.equals("DEP")) {
            return Optional.of(FlightDirection.DEPARTURE);
        }
        if (norm.equals(arr) || norm.startsWith(arr) || norm.equals("ARRIVAL") || norm.equals("ARR")) {
            return Optional.of(FlightDirection.ARRIVAL);
        }
        return Optional.empty();
    }

    private String normaliseFlightNumber(String raw) {
        return raw.replace(" ", "").toUpperCase(Locale.ROOT);
    }
}
