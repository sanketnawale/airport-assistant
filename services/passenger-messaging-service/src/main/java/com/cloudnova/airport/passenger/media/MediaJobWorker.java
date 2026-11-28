package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import com.cloudnova.airport.passenger.repo.MediaJobRepository;
import com.cloudnova.airport.passenger.repo.MediaJobStore;
import com.cloudnova.airport.passenger.telegram.TelegramException;
import com.cloudnova.airport.passenger.telegram.TelegramGateway;
import com.cloudnova.airport.passenger.telegram.TelegramMediaDownloader;
import com.cloudnova.airport.passenger.telegram.TelegramMessages;
import com.cloudnova.airport.passenger.telegram.TelegramSessionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
public class MediaJobWorker {

    private static final Logger LOG = LoggerFactory.getLogger(MediaJobWorker.class);

    private final AppProperties properties;
    private final MediaJobStore store;
    private final MediaJobRepository jobs;
    private final MediaTempStore tempStore;
    private final TelegramMediaDownloader downloader;
    private final MediaProcessingClient client;
    private final MediaResultService results;
    private final TelegramSessionService sessions;
    private final TelegramGateway gateway;
    private final String owner = "media-" + UUID.randomUUID();

    public MediaJobWorker(AppProperties properties,
                          MediaJobStore store,
                          MediaJobRepository jobs,
                          MediaTempStore tempStore,
                          TelegramMediaDownloader downloader,
                          MediaProcessingClient client,
                          MediaResultService results,
                          TelegramSessionService sessions,
                          TelegramGateway gateway) {
        this.properties = properties;
        this.store = store;
        this.jobs = jobs;
        this.tempStore = tempStore;
        this.downloader = downloader;
        this.client = client;
        this.results = results;
        this.sessions = sessions;
        this.gateway = gateway;
    }

    @Scheduled(fixedDelayString = "${app.media.worker-interval-ms:1000}")
    public void poll() {
        if (!properties.getMedia().isEnabled()) {
            return;
        }
        processOne();
    }

    public boolean processOne() {
        AppProperties.Media media = properties.getMedia();
        if (!store.acquireWorkerLease(owner, media.getWorkerLeaseSeconds())) {
            return false;
        }
        MediaJobEntity job = null;
        Path file = null;
        try {
            var claimed = store.claimNext(owner, media.getWorkerLeaseSeconds());
            if (claimed.isEmpty()) {
                return false;
            }
            job = jobs.findById(claimed.get()).orElse(null);
            if (job == null) {
                return false;
            }
            file = tempStore.create();
            store.setTempPath(job.getId(), owner, file.toString());

            long bytes = downloader.download(job.getFileId(), file, media.getMaxDownloadBytes());
            if (bytes <= 0) {
                throw new TelegramException(TelegramException.Kind.PERMANENT, 0, null,
                        "Telegram media was empty");
            }
            MediaProcessingClient.Result result = client.process(file, job.getKind());
            handleResult(job, result);
            return true;
        } catch (TelegramException e) {
            LOG.warn("Media job Telegram failure ({}, HTTP {}): {}", e.kind(), e.status(), e.getMessage());
            if (job != null) {
                if (e.kind() == TelegramException.Kind.PERMANENT) {
                    fail(job, "telegram_permanent", "media_failed");
                } else {
                    retry(job, "telegram_retryable", media);
                }
            }
            return false;
        } catch (RuntimeException e) {
            LOG.warn("Media job failed ({})", e.getClass().getSimpleName());
            if (job != null) {
                retry(job, "media_internal", media);
            }
            return false;
        } finally {
            tempStore.delete(file);
            store.releaseWorkerLease(owner);
        }
    }

    private void handleResult(MediaJobEntity job, MediaProcessingClient.Result result) {
        AppProperties.Media media = properties.getMedia();
        switch (result.status()) {
            case OK -> {
                MediaResultService.Result handled = results.handle(job, result.text());
                switch (handled) {
                    case COMPLETED -> store.markTerminalIfOwned(job.getId(), owner,
                            MediaJobEntity.Status.COMPLETED, null);
                    case SUPERSEDED -> store.markTerminalIfOwned(job.getId(), owner,
                            MediaJobEntity.Status.SUPERSEDED, "conversation_changed");
                    case RETRYABLE -> retry(job, "search_failed", media);
                }
            }
            case NO_SPEECH -> {
                if (store.markTerminalIfOwned(job.getId(), owner,
                        MediaJobEntity.Status.FAILED, "no_speech")) {
                    send(job, "media_no_speech");
                }
            }
            case UNREADABLE -> {
                if (store.markTerminalIfOwned(job.getId(), owner,
                        MediaJobEntity.Status.FAILED, "unreadable")) {
                    send(job, "media_unreadable");
                }
            }
            case RETRYABLE -> retry(job, result.errorCode(), media);
            case PERMANENT -> fail(job, result.errorCode(), "media_failed");
        }
    }

    private void retry(MediaJobEntity job, String errorCode, AppProperties.Media media) {
        if (job.getAttempts() >= media.getMaxAttempts()) {
            fail(job, errorCode, "media_failed");
            return;
        }
        Instant next = Instant.now().plusSeconds(
                (long) media.getRetryBackoffSeconds() * Math.max(1, job.getAttempts()));
        store.requeueIfOwned(job.getId(), owner, next, safeCode(errorCode));
    }

    private void fail(MediaJobEntity job, String errorCode, String messageKey) {
        if (store.markTerminalIfOwned(job.getId(), owner,
                MediaJobEntity.Status.FAILED, safeCode(errorCode))) {
            send(job, messageKey);
        }
    }

    private void send(MediaJobEntity job, String key) {
        try {
            String language = sessions.open(job.getChatId()).language();
            gateway.sendMessage(job.getChatId(), TelegramMessages.t(language, key), List.of());
        } catch (RuntimeException ignored) {
        }
    }

    private static String safeCode(String value) {
        if (value == null) {
            return "media_failed";
        }
        return value.length() > 80 ? value.substring(0, 80) : value;
    }
}
