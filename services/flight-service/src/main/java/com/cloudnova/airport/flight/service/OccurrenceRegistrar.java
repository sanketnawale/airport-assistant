package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.flight.config.FlightProperties;
import com.cloudnova.airport.flight.domain.FlightOccurrenceEntity;
import com.cloudnova.airport.flight.domain.TrackingJobEntity;
import com.cloudnova.airport.flight.provider.ProviderRegistry;
import com.cloudnova.airport.flight.repo.FlightOccurrenceRepository;
import com.cloudnova.airport.flight.repo.TrackingJobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Short, independent transactions for occurrence/job creation.
 *
 * <p>Registration is deliberately separated from {@link SubscriptionCoordinator}
 * so provider HTTP calls are never made inside a transaction and so a lost
 * insert race can be handled <em>outside</em> the failed transaction. Catching
 * a constraint violation inside the transaction that produced it would poison
 * that transaction (rollback-only); callers instead catch
 * {@link org.springframework.dao.DataIntegrityViolationException} from these
 * methods and re-read the winner's row.</p>
 */
@Service
public class OccurrenceRegistrar {

    private final FlightOccurrenceRepository occurrences;
    private final TrackingJobRepository trackingJobs;
    private final CanonicalCodec codec;
    private final FlightProperties properties;
    private final ProviderRegistry providers;

    public OccurrenceRegistrar(FlightOccurrenceRepository occurrences,
                               TrackingJobRepository trackingJobs,
                               CanonicalCodec codec,
                               FlightProperties properties,
                               ProviderRegistry providers) {
        this.occurrences = occurrences;
        this.trackingJobs = trackingJobs;
        this.codec = codec;
        this.properties = properties;
        this.providers = providers;
    }

    /**
     * Returns the canonical occurrence row, inserting it if absent. The
     * identity used for lookup and insert is exactly the unique key
     * {@code (tenant_id, provider_id, provider_flight_id, scheduled_date,
     * direction)} of {@code uq_flight_occurrence}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FlightOccurrenceEntity upsert(String tenantId, String providerId,
                                         CanonicalFlightOccurrence canonical) {
        if (!tenantId.equals(canonical.tenantId())
                || !providerId.equals(canonical.identity().providerId())) {
            throw new IllegalStateException(
                    "Provider occurrence identity does not match the request: tenant="
                            + canonical.tenantId() + ", provider=" + canonical.identity().providerId());
        }
        LocalDate date = LocalDate.parse(canonical.identity().scheduledDate());
        FlightOccurrenceEntity.Direction direction =
                FlightOccurrenceEntity.Direction.valueOf(canonical.direction().name());

        return occurrences
                .findByTenantIdAndProviderIdAndProviderFlightIdAndScheduledDateAndDirection(
                        tenantId, providerId, canonical.providerFlightId(), date, direction)
                .orElseGet(() -> {
                    FlightOccurrenceEntity entity = new FlightOccurrenceEntity();
                    entity.setId(UUID.randomUUID());
                    entity.setTimesJson("{}");
                    entity.setCodesharesJson("[]");
                    entity.setLastChanges("[]");
                    entity.setSourceStatusState("MISSING");
                    entity.setFreshness(FlightOccurrenceEntity.Freshness.UNKNOWN);
                    entity.setRetrievedAt(Instant.now());
                    codec.copyInto(OccurrenceService.withRetrievalMetadata(canonical, Instant.now()), entity);
                    return occurrences.saveAndFlush(entity);
                });
    }

    /** Creates the shared tracking job if the occurrence has none yet. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public TrackingJobEntity ensureJob(FlightOccurrenceEntity occurrence) {
        return trackingJobs.findByOccurrenceId(occurrence.getId()).orElseGet(() -> {
            TrackingJobEntity job = new TrackingJobEntity();
            job.setId(UUID.randomUUID());
            job.setTenantId(occurrence.getTenantId());
            job.setProviderId(occurrence.getProviderId());
            job.setOccurrenceId(occurrence.getId());
            job.setNextPollAt(Instant.now());
            job.setPollIntervalSeconds(resolvePollInterval(occurrence.getProviderId()));
            job.setAttemptCount(0);
            return trackingJobs.saveAndFlush(job);
        });
    }

    private int resolvePollInterval(String providerId) {
        int configured = properties.getTracking().getPollIntervalSeconds();
        long providerMinimum = providers.get(providerId)
                .map(provider -> provider.capabilities().minimumPollIntervalSeconds())
                .orElse(0L);
        return (int) Math.max(configured, providerMinimum);
    }
}
