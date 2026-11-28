package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import com.cloudnova.airport.passenger.repo.MediaJobRepository;
import com.cloudnova.airport.passenger.repo.MediaJobStore;
import com.cloudnova.airport.passenger.telegram.TelegramUpdate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MediaIntakeServiceTest {

    private final UUID passengerId = UUID.randomUUID();
    private final AppProperties properties = new AppProperties();
    private final MediaJobRepository jobs = mock(MediaJobRepository.class);
    private final MediaJobStore store = mock(MediaJobStore.class);
    private final MediaIntakeService service = new MediaIntakeService(properties, jobs, store);

    @BeforeEach
    void setUp() {
        AppProperties.Media media = properties.getMedia();
        media.setEnabled(true);
        media.setMaxDownloadBytes(1_000);
        media.setMaxAudioSeconds(60);
        media.setMaxImageDimension(1_000);
        media.setMaxImagePixels(500_000);
        media.setMaxPendingPerPassenger(1);
        media.setMaxQueue(2);
        media.setMaxPerPassengerPer10Minutes(2);
    }

    @Test
    void disabledMediaIsRejected() {
        properties.getMedia().setEnabled(false);
        assertThat(service.validate(voice(30, 500), passengerId).outcome())
                .isEqualTo(MediaIntakeService.Outcome.DISABLED);
    }

    @Test
    void acceptsVoiceAndPhotoWithinLimits() {
        assertThat(service.validate(voice(30, 500), passengerId).outcome())
                .isEqualTo(MediaIntakeService.Outcome.ACCEPTED);
        assertThat(service.validate(photo(800, 500, 500), passengerId).outcome())
                .isEqualTo(MediaIntakeService.Outcome.ACCEPTED);
    }

    @Test
    void rejectsOversizedOrUnsupportedMedia() {
        assertThat(service.validate(voice(61, 500), passengerId).outcome())
                .isEqualTo(MediaIntakeService.Outcome.TOO_LONG);
        assertThat(service.validate(voice(10, 1500), passengerId).outcome())
                .isEqualTo(MediaIntakeService.Outcome.TOO_LARGE);
        assertThat(service.validate(voiceWithMime("video/mp4"), passengerId).outcome())
                .isEqualTo(MediaIntakeService.Outcome.UNSUPPORTED_FORMAT);
        assertThat(service.validate(photo(1_001, 500, 500), passengerId).outcome())
                .isEqualTo(MediaIntakeService.Outcome.TOO_LARGE);
        assertThat(service.validate(photo(800, 700, 500), passengerId).outcome())
                .isEqualTo(MediaIntakeService.Outcome.TOO_LARGE);
    }

    @Test
    void enforcesPerPassengerAndGlobalQueueLimits() {
        when(jobs.countByPassengerIdAndStatusIn(eq(passengerId), anyCollection()))
                .thenReturn(1L);
        assertThat(service.validate(voice(10, 100), passengerId).outcome())
                .isEqualTo(MediaIntakeService.Outcome.TOO_MANY_PENDING);

        when(jobs.countByPassengerIdAndStatusIn(eq(passengerId), anyCollection()))
                .thenReturn(0L);
        when(jobs.countByStatusIn(anyCollection())).thenReturn(2L);
        assertThat(service.validate(voice(10, 100), passengerId).outcome())
                .isEqualTo(MediaIntakeService.Outcome.QUEUE_FULL);
    }

    @Test
    void enqueueDeduplicatesAndRateLimits() {
        MediaIntakeService.Decision decision = service.validate(voice(10, 100), passengerId);
        when(jobs.countByPassengerIdAndCreatedAtAfter(eq(passengerId), any(Instant.class)))
                .thenReturn(2L);
        assertThat(service.enqueue("42", passengerId, 10, decision, 1))
                .isEqualTo(MediaIntakeService.Outcome.RATE_LIMITED);

        when(jobs.countByPassengerIdAndCreatedAtAfter(eq(passengerId), any(Instant.class)))
                .thenReturn(0L);
        when(jobs.findByTelegramUpdateIdAndKind(10, MediaJobEntity.Kind.VOICE))
                .thenReturn(Optional.of(new MediaJobEntity()));
        assertThat(service.enqueue("42", passengerId, 10, decision, 1))
                .isEqualTo(MediaIntakeService.Outcome.DUPLICATE);
    }

    @Test
    void acceptedJobIsPersistedWithTheConversationVersion() {
        MediaIntakeService.Decision decision = service.validate(voice(10, 100), passengerId);
        when(jobs.countByPassengerIdAndCreatedAtAfter(eq(passengerId), any(Instant.class)))
                .thenReturn(0L);
        when(jobs.findByTelegramUpdateIdAndKind(10, MediaJobEntity.Kind.VOICE))
                .thenReturn(Optional.empty());

        assertThat(service.enqueue("42", passengerId, 10, decision, 7))
                .isEqualTo(MediaIntakeService.Outcome.ACCEPTED);
        ArgumentCaptor<MediaJobEntity> saved = ArgumentCaptor.forClass(MediaJobEntity.class);
        verify(jobs).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getChatId()).isEqualTo("42");
        assertThat(saved.getValue().getConversationVersion()).isEqualTo(7);
        assertThat(saved.getValue().getStatus()).isEqualTo(MediaJobEntity.Status.QUEUED);
        assertThat(saved.getValue().getKind()).isEqualTo(MediaJobEntity.Kind.VOICE);
    }

    @Test
    void cancellationDelegatesToTheStore() {
        when(store.cancelForChat("42")).thenReturn(2);
        assertThat(service.cancelForChat("42")).isEqualTo(2);
    }

    private TelegramUpdate.Message voice(int duration, long size) {
        return new TelegramUpdate.Message(1, new TelegramUpdate.Chat(42), null, null,
                new TelegramUpdate.Voice("v1", "vu1", duration, "audio/ogg", size), null);
    }

    private TelegramUpdate.Message voiceWithMime(String mime) {
        return new TelegramUpdate.Message(1, new TelegramUpdate.Chat(42), null, null,
                new TelegramUpdate.Voice("v2", "vu2", 10, mime, 100L), null);
    }

    private TelegramUpdate.Message photo(int width, int height, long size) {
        return new TelegramUpdate.Message(1, new TelegramUpdate.Chat(42), null, null, null,
                new TelegramUpdate.PhotoSize("p1", "pu1", width, height, size));
    }
}
