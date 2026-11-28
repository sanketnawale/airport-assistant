package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.AirportFlightProvider;
import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightQuery;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import com.cloudnova.airport.flight.config.FlightProperties;
import com.cloudnova.airport.flight.domain.FlightOccurrenceEntity;
import com.cloudnova.airport.flight.domain.TrackingJobEntity;
import com.cloudnova.airport.flight.provider.ProviderRegistry;
import com.cloudnova.airport.flight.repo.FlightOccurrenceRepository;
import com.cloudnova.airport.flight.repo.TrackingJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Ensures one shared occurrence + one shared tracking job per operating
 * flight occurrence, no matter how many subscribers join. Codeshare
 * resolution to a single occurrence happens whenever the source publishes
 * enough information (operating flight number/date); see
 * docs/airport-integration-guide.md for the limits.
 */
@Service
public class SubscriptionCoordinator {

    private static final Logger LOG = LoggerFactory.getLogger(SubscriptionCoordinator.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ProviderRegistry providers;
    private final FlightOccurrenceRepository occurrences;
    private final TrackingJobRepository trackingJobs;
    private final OccurrenceService occurrenceService;
    private final CanonicalCodec codec;
    private final FlightProperties properties;
    private final OccurrenceRegistrar registrar;

    public SubscriptionCoordinator(ProviderRegistry providers,
                                   FlightOccurrenceRepository occurrences,
                                   TrackingJobRepository trackingJobs,
                                   OccurrenceService occurrenceService,
                                   CanonicalCodec codec,
                                   FlightProperties properties,
                                   OccurrenceRegistrar registrar) {
        this.providers = providers;
        this.occurrences = occurrences;
        this.trackingJobs = trackingJobs;
        this.occurrenceService = occurrenceService;
        this.codec = codec;
        this.properties = properties;
        this.registrar = registrar;
    }

    public record SubscriptionResult(UUID occurrenceId, UUID trackingJobId, String snapshotJson) {
    }

    /**
     * Idempotent: repeated calls for the same operating flight occurrence
     * return the same occurrence and the same tracking job. On first
     * registration the provider is queried once so the subscriber receives an
     * initial current-status response.
     *
     * <p>Not transactional: the provider call must not hold a database
     * transaction, and occurrence/job creation happens in short independent
     * transactions ({@link OccurrenceRegistrar}) so a lost insert race can be
     * handled outside the failed transaction.</p>
     */
    public SubscriptionResult subscribe(String tenantId, String providerId, String operatingFlightNumber,
                                        String scheduledDate, String directionName) {
        var provider = providers.get(providerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Unknown provider " + providerId));
        // A provider instance is bound to one tenant. Rejecting a mismatch here
        // prevents writing occurrences under a tenant the connector does not
        // serve (which previously produced 23505 on uq_flight_occurrence).
        if (!provider.tenantId().equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Provider '" + providerId + "' is configured for tenant '"
                            + provider.tenantId() + "'; request for tenant '" + tenantId + "' rejected");
        }
        FlightDirection direction = FlightDirection.valueOf(directionName);
        LocalDate date = LocalDate.parse(scheduledDate);

        // 1. Existing occurrence -> return it unchanged (idempotent path). The
        // lookup uses the same canonical identity as the unique constraint:
        // tenant + provider + provider_flight_id + date + direction.
        Optional<FlightOccurrenceEntity> existing = occurrences
                .findByTenantIdAndProviderIdAndOperatingFlightNoAndScheduledDateAndDirection(
                        tenantId, providerId, operatingFlightNumber, date, toEntityDirection(direction));
        if (existing.isPresent()) {
            return finish(existing.get());
        }

        // 2. Query the provider once for this date/direction window (no tx).
        List<NormalisationResult> results = new ArrayList<>();
        String cursor = null;
        do {
            var page = provider.queryOccurrences(new FlightQuery(
                    tenantId, direction, scheduledDate, 200, cursor, operatingFlightNumber));
            for (var r : page.items()) {
                if (r.occurrence() != null) {
                    results.add(r);
                }
            }
            cursor = page.nextCursor();
        } while (cursor != null);

        if (results.isEmpty()) {
            LOG.info("Provider {} returned no usable occurrences for {} {} {}",
                    providerId, operatingFlightNumber, scheduledDate, direction);
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "No occurrence found for " + operatingFlightNumber + " on " + scheduledDate);
        }

        // The provider returns the whole date/direction window. Only the
        // requested operating flight is stored and tracked: subscribing to one
        // flight must never create occurrence/tracking-job rows for every other
        // flight in the feed. Tenant/provider are part of the canonical
        // identity, so they are checked too.
        List<NormalisationResult> matches = results.stream()
                .filter(r -> r.occurrence().tenantId().equals(tenantId))
                .filter(r -> r.occurrence().identity().providerId().equals(providerId))
                .filter(r -> r.occurrence().operating().flightNumber().equals(operatingFlightNumber))
                .filter(r -> r.occurrence().identity().scheduledDate().equals(date.toString()))
                .filter(r -> r.occurrence().direction() == direction)
                .toList();
        if (matches.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "No occurrence for operating flight " + operatingFlightNumber);
        }

        FlightOccurrenceEntity match = null;
        for (NormalisationResult result : matches) {
            var canonical = result.occurrence();
            FlightOccurrenceEntity entity = register(canonical, tenantId, providerId);
            if (match == null) {
                match = entity;
            }
        }
        return finish(match);
    }

    /** Inserts or re-reads the canonical occurrence, tolerating a lost race. */
    private FlightOccurrenceEntity register(CanonicalFlightOccurrence canonical,
                                            String tenantId, String providerId) {
        try {
            return registrar.upsert(tenantId, providerId, canonical);
        } catch (DataIntegrityViolationException race) {
            // Another request inserted this identity first. The inner
            // transaction rolled back cleanly; re-read its committed row.
            LOG.debug("Lost occurrence insert race for {} {}; re-reading",
                    tenantId, canonical.providerFlightId());
            LocalDate date = LocalDate.parse(canonical.identity().scheduledDate());
            return occurrences
                    .findByTenantIdAndProviderIdAndProviderFlightIdAndScheduledDateAndDirection(
                            tenantId, providerId, canonical.providerFlightId(), date,
                            FlightOccurrenceEntity.Direction.valueOf(canonical.direction().name()))
                    .orElseThrow(() -> race);
        }
    }

    private SubscriptionResult finish(FlightOccurrenceEntity occurrence) {
        try {
            registrar.ensureJob(occurrence);
        } catch (DataIntegrityViolationException race) {
            // Another request created the shared job first; it stands.
            LOG.debug("Tracking job already exists for occurrence {}", occurrence.getId());
        }
        TrackingJobEntity job = trackingJobs.findByOccurrenceId(occurrence.getId()).orElseThrow();
        var canonical = codec.toCanonical(occurrence);
        String snapshot = JSON.writeValueAsString(InternalViews.view(canonical, job.getId()));
        return new SubscriptionResult(occurrence.getId(), job.getId(), snapshot);
    }

    private FlightOccurrenceEntity.Direction toEntityDirection(FlightDirection direction) {
        return FlightOccurrenceEntity.Direction.valueOf(direction.name());
    }

    /**
     * Applies one poll for a tracking job's occurrence.
     *
     * <p>Deliberately NOT transactional: the provider call must not hold a
     * database transaction open, and a retrieval failure must still commit
     * freshness/attempt bookkeeping even though {@link PollBackoff} is thrown.</p>
     */
    public void pollTrackingJob(TrackingJobEntity job, String workerId) {
        var provider = providers.get(job.getProviderId()).orElse(null);
        if (provider == null) {
            LOG.warn("Provider {} no longer configured; skipping job {}", job.getProviderId(), job.getId());
            return;
        }
        FlightOccurrenceEntity occurrence = occurrences.findById(job.getOccurrenceId()).orElseThrow();
        FlightDirection direction = FlightDirection.valueOf(occurrence.getDirection().name());
        try {
            CanonicalFlightOccurrence canonical = null;
            if (provider.capabilities().supportsGetByProviderFlightId()) {
                canonical = provider
                        .findByProviderFlightId(job.getTenantId(), occurrence.getProviderFlightId(), direction)
                        .orElse(null);
            }
            if (canonical == null && provider.capabilities().supportsQueryOccurrences()) {
                // Provider without get-by-id: query the window and match.
                var page = provider.queryOccurrences(new FlightQuery(
                        job.getTenantId(), direction, occurrence.getScheduledDate().toString(), 200, null,
                        occurrence.getOperatingFlightNo()));
                canonical = page.items().stream()
                        .map(NormalisationResult::occurrence)
                        .filter(c -> c != null && c.providerFlightId().equals(occurrence.getProviderFlightId()))
                        .findFirst()
                        .orElse(null);
                if (canonical == null) {
                    // Flight left the window (past day): not an error, keep last-known data.
                    return;
                }
            } else if (canonical == null) {
                return;
            }
            // Map canonical into a NormalisationResult to reuse merge/change logic.
            var result = new NormalisationResult(canonical, com.cloudnova.airport.contracts.flight.SnapshotType.FULL,
                    List.of());
            occurrenceService.applyIfLeasedBy(job.getId(), workerId, job.getOccurrenceId(),
                    java.time.Duration.ofSeconds(properties.getTracking().getLeaseSeconds()), result);
        } catch (AirportFlightProvider.ProviderQuotaException e) {
            markFailure(job, "quota");
            throw new PollBackoff(quotaDelay(e));
        } catch (AirportFlightProvider.ProviderUnavailableException e) {
            markFailure(job, "unavailable");
            throw new PollBackoff(backoff(job.getAttemptCount()));
        }
    }

    /** Signals the scheduler to schedule the next poll with backoff. */
    public static class PollBackoff extends RuntimeException {
        private final java.time.Duration delay;

        public PollBackoff(java.time.Duration delay) {
            super("poll failed; backing off");
            this.delay = delay;
        }

        public java.time.Duration delay() {
            return delay;
        }
    }

    private void markFailure(TrackingJobEntity job, String reason) {
        // Never hold a transaction open during network calls, and never let a
        // bookkeeping failure abort the poll batch.
        LOG.debug("Marking retrieval failure ({}) for occurrence {} job {}",
                reason, job.getOccurrenceId(), job.getId());
        try {
            occurrenceService.markRetrievalFailed(job.getOccurrenceId());
        } catch (RuntimeException e) {
            LOG.warn("Could not mark retrieval failure for {}", job.getOccurrenceId(), e);
        }
        job.setLastError(reason);
        job.setAttemptCount(job.getAttemptCount() + 1);
        trackingJobs.save(job);
    }

    private java.time.Duration quotaDelay(AirportFlightProvider.ProviderQuotaException e) {
        java.time.Duration base = e.retryAfter().orElseGet(() ->
                java.time.Duration.ofSeconds(properties.getTracking().getMinimumPollIntervalSeconds() * 5L));
        return addJitter(base);
    }

    private java.time.Duration backoff(int attempts) {
        long base = Math.min(
                properties.getTracking().getPollIntervalSeconds() * (1L << Math.min(attempts, 6)),
                properties.getTracking().getMaxBackoffSeconds());
        return addJitter(java.time.Duration.ofSeconds(base));
    }

    private java.time.Duration addJitter(java.time.Duration base) {
        int jitter = properties.getTracking().getJitterSeconds();
        if (jitter <= 0) {
            return base;
        }
        long extra = java.util.concurrent.ThreadLocalRandom.current().nextLong(jitter + 1);
        return base.plusSeconds(extra);
    }
}
