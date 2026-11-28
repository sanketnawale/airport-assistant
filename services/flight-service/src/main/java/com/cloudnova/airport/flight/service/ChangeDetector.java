package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.EventTimestamps;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Meaningful change detection between the stored snapshot and a newly merged
 * one. Metadata (sourceUpdatedAt, retrievedAt, freshness) alone is not a
 * meaningful change and must not create outbox events.
 */
@Component
public class ChangeDetector {

    public List<String> diff(CanonicalFlightOccurrence oldSnapshot, CanonicalFlightOccurrence newSnapshot) {
        List<String> changes = new ArrayList<>();
        if (oldSnapshot == null) {
            return changes;
        }
        if (!Objects.equals(oldSnapshot.status(), newSnapshot.status())) {
            changes.add("status");
        }
        if (!Objects.equals(oldSnapshot.sourceStatus().valueOrNull(), newSnapshot.sourceStatus().valueOrNull())) {
            changes.add("sourceStatus");
        }
        diffTimes(oldSnapshot, newSnapshot, changes);
        diffText("terminal", oldSnapshot.terminal(), newSnapshot.terminal(), changes);
        diffText("gate", oldSnapshot.gate(), newSnapshot.gate(), changes);
        diffText("checkInArea", oldSnapshot.checkInArea(), newSnapshot.checkInArea(), changes);
        diffText("baggageBelt", oldSnapshot.baggageBelt(), newSnapshot.baggageBelt(), changes);
        diffText("originIata", oldSnapshot.originIata(), newSnapshot.originIata(), changes);
        diffText("originIcao", oldSnapshot.originIcao(), newSnapshot.originIcao(), changes);
        diffText("destinationIata", oldSnapshot.destinationIata(), newSnapshot.destinationIata(), changes);
        diffText("destinationIcao", oldSnapshot.destinationIcao(), newSnapshot.destinationIcao(), changes);
        return changes;
    }

    private void diffTimes(CanonicalFlightOccurrence oldSnapshot,
                           CanonicalFlightOccurrence newSnapshot,
                           List<String> changes) {
        var oldTimes = oldSnapshot.times().all();
        var newTimes = newSnapshot.times().all();
        for (var kind : oldTimes.keySet()) {
            var mergedNew = newTimes.get(kind);
            if (mergedNew == null) {
                continue;
            }
            EventTimestamps.EventTime o = oldTimes.get(kind);
            EventTimestamps.EventTime n = mergedNew;
            if (!sameTime(o.scheduled(), n.scheduled())) changes.add("times." + kind + ".scheduled");
            if (!sameTime(o.estimated(), n.estimated())) changes.add("times." + kind + ".estimated");
            if (!sameTime(o.actual(), n.actual())) changes.add("times." + kind + ".actual");
        }
        for (var kind : newTimes.keySet()) {
            if (!oldTimes.containsKey(kind)) {
                var n = newTimes.get(kind);
                if (n.scheduled().isPresent() || n.estimated().isPresent() || n.actual().isPresent()) {
                    changes.add("times." + kind + ".added");
                }
            }
        }
    }

    private boolean sameFieldValue(com.cloudnova.airport.contracts.flight.FieldValue<?> a,
                                   com.cloudnova.airport.contracts.flight.FieldValue<?> b) {
        return Objects.equals(a.state(), b.state()) && Objects.equals(a.valueOrNull(), b.valueOrNull());
    }

    private void diffText(String path,
                          com.cloudnova.airport.contracts.flight.FieldValue<String> oldV,
                          com.cloudnova.airport.contracts.flight.FieldValue<String> newV,
                          List<String> changes) {
        if (!sameFieldValue(oldV, newV)) {
            changes.add(path);
        }
    }

    private boolean sameTime(com.cloudnova.airport.contracts.flight.FieldValue<java.time.Instant> a,
                             com.cloudnova.airport.contracts.flight.FieldValue<java.time.Instant> b) {
        return sameFieldValue(a, b);
    }
}
