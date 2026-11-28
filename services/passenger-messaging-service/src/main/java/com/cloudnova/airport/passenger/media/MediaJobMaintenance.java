package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import com.cloudnova.airport.passenger.repo.MediaJobStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;

@Component
public class MediaJobMaintenance {

    private static final Logger LOG = LoggerFactory.getLogger(MediaJobMaintenance.class);
    private static final EnumSet<MediaJobEntity.Status> TERMINAL = EnumSet.of(
            MediaJobEntity.Status.COMPLETED, MediaJobEntity.Status.FAILED,
            MediaJobEntity.Status.CANCELLED, MediaJobEntity.Status.SUPERSEDED);

    private final AppProperties properties;
    private final MediaJobStore store;
    private final MediaTempStore tempStore;

    public MediaJobMaintenance(AppProperties properties, MediaJobStore store,
                               MediaTempStore tempStore) {
        this.properties = properties;
        this.store = store;
        this.tempStore = tempStore;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void startupCleanup() {
        cleanupFiles();
    }

    @Scheduled(fixedDelayString = "${app.media.cleanup-interval-ms:600000}")
    public void maintain() {
        AppProperties.Media media = properties.getMedia();
        int requeued = store.requeueExpiredLeases(media.getMaxAttempts());
        int deletedJobs = store.deleteTerminalBefore(TERMINAL,
                Instant.now().minus(Duration.ofHours(media.getJobRetentionHours())));
        int deletedFiles = cleanupFiles();
        if (requeued > 0 || deletedJobs > 0 || deletedFiles > 0) {
            LOG.info("Media maintenance: requeued={}, deletedJobs={}, deletedFiles={}",
                    requeued, deletedJobs, deletedFiles);
        }
    }

    private int cleanupFiles() {
        return tempStore.cleanupOlderThan(
                Duration.ofMinutes(properties.getMedia().getTempRetentionMinutes()));
    }
}
