package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.flight.config.FlightProperties;
import com.cloudnova.airport.flight.domain.TrackingJobEntity;
import com.cloudnova.airport.flight.repo.FlightOccurrenceRepository;
import com.cloudnova.airport.flight.repo.TrackingJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Poll loop.
 *
 * <p>Leases are acquired in a short transaction (FOR UPDATE SKIP LOCKED +
 * conditional UPDATE), then the provider call happens OUTSIDE any database
 * transaction so provider latency never holds connections. Failures use
 * retry/backoff with jitter and are quota-aware (Retry-After).</p>
 */
@Component
public class TrackingScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(TrackingScheduler.class);

    private final TrackingJobRepository trackingJobs;
    private final FlightOccurrenceRepository occurrences;
    private final SubscriptionCoordinator coordinator;
    private final TransactionTemplate tx;
    private final FlightProperties properties;
    private final String workerId;

    public TrackingScheduler(TrackingJobRepository trackingJobs,
                             FlightOccurrenceRepository occurrences,
                             SubscriptionCoordinator coordinator,
                             PlatformTransactionManager transactionManager,
                             FlightProperties properties) {
        this.trackingJobs = trackingJobs;
        this.occurrences = occurrences;
        this.coordinator = coordinator;
        this.properties = properties;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.workerId = "worker-" + UUID.randomUUID();
    }

    @Scheduled(fixedDelayString = "${app.tracking.scheduler-ms:5000}")
    public void run() {
        try {
            int processed = processBatch();
            if (processed > 0) {
                LOG.debug("Tracking batch processed {} jobs", processed);
            }
        } catch (Exception e) {
            LOG.warn("Tracking batch failed: {}", e.toString());
        }
    }

    int processBatch() {
        List<UUID> locked = tx.execute(status ->
                trackingJobs.lockDueJobIds(Instant.now(), properties.getTracking().getBatchSize()));
        if (locked == null || locked.isEmpty()) {
            return 0;
        }
        Instant now = Instant.now();
        Integer acquired = tx.execute(status -> trackingJobs.acquireLeases(
                locked, workerId, now.plusSeconds(properties.getTracking().getLeaseSeconds()), Instant.now()));
        if (acquired == null || acquired == 0) {
            return 0;
        }
        List<TrackingJobEntity> jobs = tx.execute(status ->
                trackingJobs.findByIdInAndLeaseOwner(locked, workerId));
        int processed = 0;
        for (TrackingJobEntity job : jobs) {
            processOne(job);
            processed++;
        }
        return processed;
    }

    private void processOne(TrackingJobEntity job) {
        try {
            coordinator.pollTrackingJob(job, workerId);
            scheduleNext(job, Duration.ofSeconds(job.getPollIntervalSeconds()));
        } catch (SubscriptionCoordinator.PollBackoff e) {
            scheduleNext(job, e.delay());
        } catch (RuntimeException e) {
            // Unexpected failure: keep the lease so it expires and another
            // worker can recover, but do not crash the batch.
            LOG.warn("Unexpected poll failure for job {}", job.getId(), e);
        } finally {
            release(job);
        }
    }

    private void scheduleNext(TrackingJobEntity job, Duration delay) {
        trackingJobs.findById(job.getId()).ifPresent(current -> {
            current.setNextPollAt(Instant.now().plus(delay));
            current.setLastError(job.getLastError());
            current.setAttemptCount(job.getAttemptCount());
            trackingJobs.save(current);
        });
    }

    private void release(TrackingJobEntity job) {
        tx.executeWithoutResult(status ->
                trackingJobs.releaseLeases(List.of(job.getId()), workerId, Instant.now()));
    }
}
