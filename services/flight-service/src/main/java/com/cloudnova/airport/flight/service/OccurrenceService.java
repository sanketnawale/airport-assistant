package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.EventTimestamps;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import com.cloudnova.airport.contracts.flight.SnapshotType;
import com.cloudnova.airport.flight.domain.FlightOccurrenceEntity;
import com.cloudnova.airport.flight.domain.OutboxEventEntity;
import com.cloudnova.airport.flight.repo.FlightOccurrenceRepository;
import com.cloudnova.airport.flight.repo.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Applies provider snapshots to stored occurrences and writes durable outbox
 * events in the SAME transaction as the data change (transactional outbox).
 */
@Service
public class OccurrenceService {

    private static final Logger LOG = LoggerFactory.getLogger(OccurrenceService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final FlightOccurrenceRepository occurrences;
    private final OutboxEventRepository outbox;
    private final CanonicalCodec codec;
    private final ChangeDetector changeDetector;
    private final com.cloudnova.airport.flight.repo.TrackingJobRepository trackingJobs;

    public OccurrenceService(FlightOccurrenceRepository occurrences,
                             OutboxEventRepository outbox,
                             CanonicalCodec codec,
                             ChangeDetector changeDetector,
                             com.cloudnova.airport.flight.repo.TrackingJobRepository trackingJobs) {
        this.occurrences = occurrences;
        this.outbox = outbox;
        this.codec = codec;
        this.changeDetector = changeDetector;
        this.trackingJobs = trackingJobs;
    }

    /**
     * Applies a poll result only while the caller still owns an unexpired
     * lease. Lease renewal and the data/outbox change commit in one
     * transaction: a worker that lost its lease (slow provider call, lease
     * expired, another worker took over) cannot overwrite fresher data.
     *
     * @return true when the snapshot was applied, false when the lease was lost
     */
    @Transactional
    public boolean applyIfLeasedBy(UUID jobId, String workerId, UUID occurrenceId,
                                   java.time.Duration leaseDuration, NormalisationResult result) {
        Instant now = Instant.now();
        int renewed = trackingJobs.renewLease(jobId, workerId, now.plus(leaseDuration), now);
        if (renewed == 0) {
            LOG.warn("Lease for job {} is no longer held by {}; skipping stale snapshot", jobId, workerId);
            return false;
        }
        apply(occurrenceId, result);
        return true;
    }

    /**
     * @return the saved entity and the list of meaningful changes (empty for
     * a first snapshot).
     */
    @Transactional
    public Applied apply(UUID occurrenceId, NormalisationResult result) {        FlightOccurrenceEntity entity = occurrences.findById(occurrenceId).orElseThrow();
        CanonicalFlightOccurrence oldSnapshot = codec.toCanonical(entity);
        CanonicalFlightOccurrence merged = merge(oldSnapshot, result.occurrence(), result.snapshotType());
        List<String> changes = changeDetector.diff(oldSnapshot, merged);

        merged = withRetrievalMetadata(merged, Instant.now());
        codec.copyInto(merged, entity);
        entity.setLastChanges(JSON.writeValueAsString(changes));
        occurrences.save(entity);

        if (!changes.isEmpty()) {
            UUID eventId = UUID.randomUUID();
            OutboxEventEntity event = new OutboxEventEntity();
            event.setId(eventId);
            event.setTenantId(entity.getTenantId());
            event.setOccurrenceId(occurrenceId);
            event.setEventType("FLIGHT_UPDATED");
            event.setPayload(JSON.writeValueAsString(Map.of(
                    "eventId", eventId.toString(),
                    "eventType", "FLIGHT_UPDATED",
                    "tenantId", entity.getTenantId(),
                    "providerId", entity.getProviderId(),
                    "providerFlightId", entity.getProviderFlightId(),
                    "scheduledDate", entity.getScheduledDate().toString(),
                    "direction", entity.getDirection().name(),
                    "operatingFlightNumber", entity.getOperatingFlightNo(),
                    "changes", changes,
                    "occurrence", occurrencePayload(merged))));
            event.setDeliveryAttempts(0);
            event.setNextAttemptAt(Instant.now());
            outbox.save(event);
            LOG.debug("Outbox event {} for occurrence {} changes={}", eventId, occurrenceId, changes);
        }
        return new Applied(entity, changes);
    }

    private Map<String, Object> occurrencePayload(CanonicalFlightOccurrence c) {
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("operatingFlightNumber", c.operating().flightNumber());
        payload.put("direction", c.direction().name());
        payload.put("status", c.status().name());
        payload.put("sourceStatus", c.sourceStatus().valueOrNull());
        payload.put("terminal", c.terminal().valueOrNull());
        payload.put("gate", c.gate().valueOrNull());
        payload.put("baggageBelt", c.baggageBelt().valueOrNull());
        payload.put("freshness", c.freshness().name());
        var times = new java.util.LinkedHashMap<String, Object>();
        c.times().all().forEach((kind, t) -> {
            // LinkedHashMap, not Map.of: a cleared/absent timestamp is null and
            // Map.of rejects null values.
            var time = new java.util.LinkedHashMap<String, Object>();
            time.put("scheduled", t.scheduled().valueOrNull());
            time.put("estimated", t.estimated().valueOrNull());
            time.put("actual", t.actual().valueOrNull());
            times.put(kind.name(), time);
        });
        payload.put("times", times);
        return payload;
    }

    static CanonicalFlightOccurrence withRetrievalMetadata(CanonicalFlightOccurrence c, Instant now) {
        return new CanonicalFlightOccurrence(
                c.tenantId(), c.identity(), c.providerFlightId(), c.operating(), c.marketingCodeshares(),
                c.direction(), c.airportIata(), c.airportIcao(),
                c.originIata(), c.destinationIata(), c.originIcao(), c.destinationIcao(),
                c.airportTimezone(), c.times(), c.terminal(), c.gate(), c.checkInArea(), c.baggageBelt(),
                c.status(), c.sourceStatus(), c.sourceUpdatedAt(),
                now,
                com.cloudnova.airport.contracts.flight.FreshnessState.CURRENT);
    }

    /**
     * Merge semantics:
     * <ul>
     *   <li>FULL snapshot: absent field means the source has no value - stored
     *       value is cleared. INVALID values keep the previous stored value
     *       (a broken field must not erase known-good data).</li>
     *   <li>PARTIAL snapshot: only PRESENT and CLEARED fields modify the stored
     *       snapshot; MISSING keeps the previous value; INVALID keeps it too.</li>
     * </ul>
     */
    static CanonicalFlightOccurrence merge(CanonicalFlightOccurrence oldSnapshot,
                                           CanonicalFlightOccurrence snapshot,
                                           SnapshotType snapshotType) {
        if (oldSnapshot == null) {
            // First snapshot: FULL semantics (absent == source has no value).
            return snapshot;
        }
        boolean full = snapshotType == SnapshotType.FULL;
        return new CanonicalFlightOccurrence(
                oldSnapshot.tenantId(),
                oldSnapshot.identity(),
                oldSnapshot.providerFlightId(),
                pickIdentity(snapshot, oldSnapshot),
                oldSnapshot.marketingCodeshares(),
                oldSnapshot.direction(),
                oldSnapshot.airportIata(),
                oldSnapshot.airportIcao(),
                pick(snapshot.originIata(), oldSnapshot.originIata(), full),
                pick(snapshot.destinationIata(), oldSnapshot.destinationIata(), full),
                pick(snapshot.originIcao(), oldSnapshot.originIcao(), full),
                pick(snapshot.destinationIcao(), oldSnapshot.destinationIcao(), full),
                oldSnapshot.airportTimezone(),
                mergeTimes(oldSnapshot.times(), snapshot.times(), full),
                pick(snapshot.terminal(), oldSnapshot.terminal(), full),
                pick(snapshot.gate(), oldSnapshot.gate(), full),
                pick(snapshot.checkInArea(), oldSnapshot.checkInArea(), full),
                pick(snapshot.baggageBelt(), oldSnapshot.baggageBelt(), full),
                pickStatus(snapshot.status(), oldSnapshot.status()),
                pickSourceStatus(snapshot.sourceStatus(), oldSnapshot.sourceStatus()),
                pickInstant(snapshot.sourceUpdatedAt(), oldSnapshot.sourceUpdatedAt(), full),
                oldSnapshot.retrievedAt(),
                oldSnapshot.freshness());
    }

    private static CanonicalFlightOccurrence.Airline pickIdentity(CanonicalFlightOccurrence snapshot,
                                                                  CanonicalFlightOccurrence oldSnapshot) {
        if (snapshot.operating().flightNumber() != null && !snapshot.operating().flightNumber().isBlank()) {
            return snapshot.operating();
        }
        return oldSnapshot.operating();
    }

    private static <T> com.cloudnova.airport.contracts.flight.FieldValue<T> pick(
            com.cloudnova.airport.contracts.flight.FieldValue<T> incoming,
            com.cloudnova.airport.contracts.flight.FieldValue<T> previous,
            boolean full) {
        return switch (incoming.state()) {
            case PRESENT, CLEARED -> incoming;
            case INVALID -> previous; // never let a broken field erase known-good data
            case MISSING -> full ? incoming : previous;
        };
    }

    private static com.cloudnova.airport.contracts.flight.FlightStatus pickStatus(
            com.cloudnova.airport.contracts.flight.FlightStatus incoming,
            com.cloudnova.airport.contracts.flight.FlightStatus previous) {
        return incoming == com.cloudnova.airport.contracts.flight.FlightStatus.UNKNOWN ? previous : incoming;
    }

    private static com.cloudnova.airport.contracts.flight.FieldValue<String> pickSourceStatus(
            com.cloudnova.airport.contracts.flight.FieldValue<String> incoming,
            com.cloudnova.airport.contracts.flight.FieldValue<String> previous) {
        return switch (incoming.state()) {
            case PRESENT, CLEARED -> incoming;
            case INVALID, MISSING -> previous;
        };
    }

    private static com.cloudnova.airport.contracts.flight.FieldValue<Instant> pickInstant(
            com.cloudnova.airport.contracts.flight.FieldValue<Instant> incoming,
            com.cloudnova.airport.contracts.flight.FieldValue<Instant> previous,
            boolean full) {
        return pick(incoming, previous, full);
    }

    private static EventTimestamps mergeTimes(EventTimestamps oldTimes, EventTimestamps newTimes, boolean full) {
        EventTimestamps merged = new EventTimestamps();
        var kinds = new java.util.LinkedHashSet<>(oldTimes.all().keySet());
        kinds.addAll(newTimes.all().keySet());
        for (var kind : kinds) {
            var n = newTimes.get(kind);
            if (n.isEmpty()) {
                if (!full) {
                    oldTimes.get(kind).ifPresent(t -> merged.put(kind, t));
                }
                continue;
            }
            var t = n.orElseThrow();
            var o = oldTimes.get(kind);
            merged.put(kind, new EventTimestamps.EventTime(
                    pick(t.scheduled(), o.map(x -> x.scheduled()).orElse(missing()), full),
                    pick(t.estimated(), o.map(x -> x.estimated()).orElse(missing()), full),
                    pick(t.actual(), o.map(x -> x.actual()).orElse(missing()), full)));
        }
        return merged;
    }

    private static <T> com.cloudnova.airport.contracts.flight.FieldValue<T> missing() {
        return com.cloudnova.airport.contracts.flight.FieldValue.missing();
    }

    /** Marks the occurrence as a failed retrieval without touching last-known data. */
    @Transactional
    public void markRetrievalFailed(UUID occurrenceId) {
        occurrences.findById(occurrenceId).ifPresent(e -> {
            e.setRetrievalFailedAt(Instant.now());
            if (e.getRetrievedAt() == null || e.getFreshness() == FlightOccurrenceEntity.Freshness.UNKNOWN) {
                e.setFreshness(FlightOccurrenceEntity.Freshness.UNKNOWN);
            } else {
                e.setFreshness(FlightOccurrenceEntity.Freshness.RETRIEVAL_FAILED);
            }
            occurrences.save(e);
        });
    }

    public record Applied(FlightOccurrenceEntity entity, List<String> changes) {
    }
}
