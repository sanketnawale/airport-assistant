package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.EventTimestamps;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightEventKind;
import com.cloudnova.airport.contracts.flight.FlightStatus;
import com.cloudnova.airport.contracts.flight.FieldValue;
import com.cloudnova.airport.contracts.flight.FreshnessState;
import com.cloudnova.airport.flight.domain.FlightOccurrenceEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence.Airline;

/**
 * Entity/canonical conversions and the times JSON codec.
 *
 * <p>Known limitation (documented in docs/architecture.md): for simple text
 * fields (terminal, gate, origin, destination) CLEARED and MISSING both end
 * up NULL after merge. Status and timestamps keep the full state distinction.
 */
@Component
public class CanonicalCodec {

    private record Stored(String state, String value) {
    }

    private final ObjectMapper mapper;

    CanonicalCodec(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public CanonicalFlightOccurrence toCanonical(FlightOccurrenceEntity e) {
        EventTimestamps times = readTimes(e.getTimesJson());
        FlightDirection direction = FlightDirection.valueOf(e.getDirection().name());
        return new CanonicalFlightOccurrence(
                e.getTenantId(),
                new com.cloudnova.airport.contracts.flight.OccurrenceIdentity(
                        e.getTenantId(), e.getProviderId(), e.getOperatingFlightNo(),
                        e.getScheduledDate().toString(), e.getAirportIata()),
                e.getProviderFlightId(),
                new Airline(e.getOperatingAirlineIata(), e.getOperatingAirlineIcao(), e.getOperatingFlightNo()),
                readCodeshares(e.getCodesharesJson()),
                direction,
                e.getAirportIata(),
                e.getAirportIcao(),
                textOrNull(e.getOriginIata()),
                textOrNull(e.getDestinationIata()),
                textOrNull(e.getOriginIcao()),
                textOrNull(e.getDestinationIcao()),
                e.getAirportTimezone(),
                times,
                textOrNull(e.getTerminal()),
                textOrNull(e.getGate()),
                textOrNull(e.getCheckInArea()),
                textOrNull(e.getBaggageBelt()),
                FlightStatus.valueOf(e.getStatus()),
                sourceStatusOf(e),
                e.getSourceUpdatedAt() == null ? FieldValue.missing() : FieldValue.present(e.getSourceUpdatedAt()),
                e.getRetrievedAt(),
                FreshnessState.valueOf(e.getFreshness().name()));
    }

    private FieldValue<String> sourceStatusOf(FlightOccurrenceEntity e) {
        if (e.getSourceStatus() == null) {
            return switch (e.getSourceStatusState()) {
                case "CLEARED" -> FieldValue.cleared();
                case "INVALID" -> FieldValue.invalid("stored invalid status");
                default -> FieldValue.missing();
            };
        }
        return FieldValue.present(e.getSourceStatus());
    }

    private FieldValue<String> textOrNull(String value) {
        return value == null ? FieldValue.missing() : FieldValue.present(value);
    }

    private EventTimestamps readTimes(String json) {
        EventTimestamps ts = new EventTimestamps();
        if (json == null || json.isBlank()) {
            return ts;
        }
        var root = mapper.readTree(json);
        root.properties().forEach(prop -> {
            FlightEventKind kind = FlightEventKind.valueOf(prop.getKey());
            var each = prop.getValue();
            FieldValue<Instant> scheduled = storedToInstant(each.get("scheduled"));
            FieldValue<Instant> estimated = storedToInstant(each.get("estimated"));
            FieldValue<Instant> actual = storedToInstant(each.get("actual"));
            ts.put(kind, new EventTimestamps.EventTime(scheduled, estimated, actual));
        });
        return ts;
    }

    private FieldValue<Instant> storedToInstant(tools.jackson.databind.JsonNode node) {
        if (node == null || node.isMissingNode()) {
            return FieldValue.missing();
        }
        String state = node.path("state").asStringOpt().orElse("MISSING");
        return switch (state) {
            case "PRESENT" -> FieldValue.present(Instant.parse(node.path("value").asString()));
            case "CLEARED" -> FieldValue.cleared();
            case "INVALID" -> FieldValue.invalid("stored invalid timestamp");
            default -> FieldValue.missing();
        };
    }

    private List<Airline> readCodeshares(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        List<Airline> out = new ArrayList<>();
        var root = mapper.readTree(json);
        if (root.isArray()) {
            for (var node : root) {
                out.add(new Airline(node.path("airlineIata").asStringOpt().orElse(null),
                        node.path("airlineIcao").asStringOpt().orElse(null),
                        node.path("flightNumber").asString()));
            }
        }
        return out;
    }

    public String timesToJson(CanonicalFlightOccurrence occurrence) {
        Map<String, Object> out = new LinkedHashMap<>();
        occurrence.times().all().forEach((kind, time) -> out.put(kind.name(), Map.of(
                "scheduled", stored(time.scheduled()),
                "estimated", stored(time.estimated()),
                "actual", stored(time.actual()))));
        return mapper.writeValueAsString(out);
    }

    private Map<String, String> stored(FieldValue<Instant> v) {
        return switch (v.state()) {
            case PRESENT -> Map.of("state", "PRESENT", "value", v.valueOrNull().toString());
            case MISSING -> Map.of("state", "MISSING");
            case CLEARED -> Map.of("state", "CLEARED");
            case INVALID -> Map.of("state", "INVALID");
        };
    }

    public String codesharesToJson(CanonicalFlightOccurrence occurrence) {
        return mapper.writeValueAsString(occurrence.marketingCodeshares());
    }

    /** Writes a merged canonical occurrence into the entity. */
    public void copyInto(CanonicalFlightOccurrence c, FlightOccurrenceEntity e) {
        e.setTenantId(c.tenantId());
        e.setProviderId(c.identity().providerId());
        e.setProviderFlightId(c.providerFlightId());
        e.setScheduledDate(LocalDate.parse(c.identity().scheduledDate()));
        e.setDirection(FlightOccurrenceEntity.Direction.valueOf(c.direction().name()));
        e.setOperatingFlightNo(c.operating().flightNumber());
        e.setOperatingAirlineIata(c.operating().airlineIata());
        e.setOperatingAirlineIcao(c.operating().airlineIcao());
        e.setAirportIata(c.airportIata());
        e.setAirportIcao(c.airportIcao());
        e.setOriginIata(c.originIata().valueOrNull());
        e.setOriginIcao(c.originIcao().valueOrNull());
        e.setDestinationIata(c.destinationIata().valueOrNull());
        e.setDestinationIcao(c.destinationIcao().valueOrNull());
        e.setAirportTimezone(c.airportTimezone());
        e.setTimesJson(timesToJson(c));
        e.setCodesharesJson(codesharesToJson(c));
        e.setTerminal(c.terminal().valueOrNull());
        e.setGate(c.gate().valueOrNull());
        e.setCheckInArea(c.checkInArea().valueOrNull());
        e.setBaggageBelt(c.baggageBelt().valueOrNull());
        e.setStatus(c.status().name());
        e.setSourceStatus(c.sourceStatus().valueOrNull());
        e.setSourceStatusState(c.sourceStatus().state().name());
        e.setSourceUpdatedAt(c.sourceUpdatedAt().valueOrNull());
        e.setRetrievedAt(c.retrievedAt());
        e.setFreshness(FlightOccurrenceEntity.Freshness.valueOf(c.freshness().name()));
    }
}
