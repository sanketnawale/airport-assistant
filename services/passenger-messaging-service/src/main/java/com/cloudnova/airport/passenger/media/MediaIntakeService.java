package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import com.cloudnova.airport.passenger.repo.MediaJobRepository;
import com.cloudnova.airport.passenger.repo.MediaJobStore;
import com.cloudnova.airport.passenger.telegram.TelegramUpdate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.EnumSet;
import java.util.UUID;

@Service
public class MediaIntakeService {

    public enum Outcome {
        ACCEPTED, DUPLICATE, DISABLED, TOO_LARGE, TOO_LONG, UNSUPPORTED_FORMAT,
        TOO_MANY_PENDING, RATE_LIMITED, QUEUE_FULL
    }

    public record Decision(Outcome outcome, MediaJobEntity.Kind kind, String fileId,
                           String fileUniqueId) {
        public boolean accepted() {
            return outcome == Outcome.ACCEPTED;
        }
    }

    private static final EnumSet<MediaJobEntity.Status> ACTIVE =
            EnumSet.of(MediaJobEntity.Status.QUEUED, MediaJobEntity.Status.PROCESSING);

    private final AppProperties properties;
    private final MediaJobRepository jobs;
    private final MediaJobStore store;

    public MediaIntakeService(AppProperties properties, MediaJobRepository jobs, MediaJobStore store) {
        this.properties = properties;
        this.jobs = jobs;
        this.store = store;
    }

    public Decision validate(TelegramUpdate.Message message, UUID passengerId) {
        AppProperties.Media media = properties.getMedia();
        if (!media.isEnabled()) {
            return new Decision(Outcome.DISABLED, null, null, null);
        }
        if (message.voice() != null) {
            TelegramUpdate.Voice voice = message.voice();
            if (voice.durationSeconds() > media.getMaxAudioSeconds()) {
                return new Decision(Outcome.TOO_LONG, MediaJobEntity.Kind.VOICE,
                        voice.fileId(), voice.fileUniqueId());
            }
            if (voice.fileSize() != null && voice.fileSize() > media.getMaxDownloadBytes()) {
                return new Decision(Outcome.TOO_LARGE, MediaJobEntity.Kind.VOICE,
                        voice.fileId(), voice.fileUniqueId());
            }
            if (voice.mimeType() != null && !voice.mimeType().toLowerCase().startsWith("audio/")) {
                return new Decision(Outcome.UNSUPPORTED_FORMAT, MediaJobEntity.Kind.VOICE,
                        voice.fileId(), voice.fileUniqueId());
            }
            return capacity(MediaJobEntity.Kind.VOICE, voice.fileId(), voice.fileUniqueId(), passengerId);
        }
        if (message.photo() != null) {
            TelegramUpdate.PhotoSize photo = message.photo();
            if (photo.fileSize() != null && photo.fileSize() > media.getMaxDownloadBytes()) {
                return new Decision(Outcome.TOO_LARGE, MediaJobEntity.Kind.PHOTO,
                        photo.fileId(), photo.fileUniqueId());
            }
            if (photo.width() > media.getMaxImageDimension()
                    || photo.height() > media.getMaxImageDimension()
                    || (long) photo.width() * photo.height() > media.getMaxImagePixels()) {
                return new Decision(Outcome.TOO_LARGE, MediaJobEntity.Kind.PHOTO,
                        photo.fileId(), photo.fileUniqueId());
            }
            return capacity(MediaJobEntity.Kind.PHOTO, photo.fileId(), photo.fileUniqueId(), passengerId);
        }
        return new Decision(Outcome.UNSUPPORTED_FORMAT, null, null, null);
    }

    private Decision capacity(MediaJobEntity.Kind kind, String fileId, String uniqueId,
                               UUID passengerId) {
        long recent = jobs.countByPassengerIdAndCreatedAtAfter(passengerId,
                Instant.now().minusSeconds(600));
        if (recent >= properties.getMedia().getMaxPerPassengerPer10Minutes()) {
            return new Decision(Outcome.RATE_LIMITED, kind, fileId, uniqueId);
        }
        long pending = jobs.countByPassengerIdAndStatusIn(passengerId, ACTIVE);
        long queue = jobs.countByStatusIn(ACTIVE);
        if (pending >= properties.getMedia().getMaxPendingPerPassenger()) {
            return new Decision(Outcome.TOO_MANY_PENDING, kind, fileId, uniqueId);
        }
        if (queue >= properties.getMedia().getMaxQueue()) {
            return new Decision(Outcome.QUEUE_FULL, kind, fileId, uniqueId);
        }
        return new Decision(Outcome.ACCEPTED, kind, fileId, uniqueId);
    }

    @Transactional
    public Outcome enqueue(String chatId, UUID passengerId, long updateId,
                           Decision decision, long conversationVersion) {
        if (!decision.accepted()) {
            return decision.outcome();
        }
        long recent = jobs.countByPassengerIdAndCreatedAtAfter(passengerId,
                Instant.now().minusSeconds(600));
        if (recent >= properties.getMedia().getMaxPerPassengerPer10Minutes()) {
            return Outcome.RATE_LIMITED;
        }
        if (jobs.findByTelegramUpdateIdAndKind(updateId, decision.kind()).isPresent()) {
            return Outcome.DUPLICATE;
        }
        MediaJobEntity job = new MediaJobEntity();
        job.setId(UUID.randomUUID());
        job.setPassengerId(passengerId);
        job.setChatId(chatId);
        job.setTelegramUpdateId(updateId);
        job.setKind(decision.kind());
        job.setFileId(decision.fileId());
        job.setFileUniqueId(decision.fileUniqueId());
        job.setStatus(MediaJobEntity.Status.QUEUED);
        job.setNextAttemptAt(Instant.now().minusSeconds(1));
        job.setConversationVersion(conversationVersion);
        try {
            jobs.saveAndFlush(job);
            return Outcome.ACCEPTED;
        } catch (DataIntegrityViolationException duplicate) {
            return Outcome.DUPLICATE;
        }
    }

    public int cancelForChat(String chatId) {
        return store.cancelForChat(chatId);
    }
}
