package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.domain.TelegramConversationEntity;
import com.cloudnova.airport.passenger.repo.MediaJobRepository;
import com.cloudnova.airport.passenger.repo.MediaJobStore;
import com.cloudnova.airport.passenger.telegram.TelegramGateway;
import com.cloudnova.airport.passenger.telegram.TelegramMediaDownloader;
import com.cloudnova.airport.passenger.telegram.TelegramSessionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MediaJobWorkerTest {

    private final UUID jobId = UUID.randomUUID();
    private final UUID passengerId = UUID.randomUUID();
    private final AppProperties properties = new AppProperties();
    private final MediaJobStore store = mock(MediaJobStore.class);
    private final MediaJobRepository jobs = mock(MediaJobRepository.class);
    private final MediaTempStore tempStore = mock(MediaTempStore.class);
    private final TelegramMediaDownloader downloader = mock(TelegramMediaDownloader.class);
    private final MediaProcessingClient client = mock(MediaProcessingClient.class);
    private final MediaResultService results = mock(MediaResultService.class);
    private final TelegramSessionService sessions = mock(TelegramSessionService.class);
    private final TelegramGateway gateway = mock(TelegramGateway.class);
    private final MediaJobWorker worker = new MediaJobWorker(properties, store, jobs, tempStore,
            downloader, client, results, sessions, gateway);

    private MediaJobEntity job;
    private Path temp;

    @BeforeEach
    void setUp() throws Exception {
        AppProperties.Media media = properties.getMedia();
        media.setEnabled(true);
        media.setMaxAttempts(3);
        media.setWorkerLeaseSeconds(120);
        media.setMaxDownloadBytes(1_000);
        temp = Files.createTempFile("media-worker-", ".bin");
        job = new MediaJobEntity();
        job.setId(jobId);
        job.setPassengerId(passengerId);
        job.setChatId("42");
        job.setKind(MediaJobEntity.Kind.VOICE);
        job.setFileId("file-1");
        job.setStatus(MediaJobEntity.Status.PROCESSING);
        job.setAttempts(1);
        when(store.acquireWorkerLease(anyString(), anyInt())).thenReturn(true);
        when(store.claimNext(anyString(), anyInt())).thenReturn(Optional.of(jobId));
        when(jobs.findById(jobId)).thenReturn(Optional.of(job));
        when(tempStore.create()).thenReturn(temp);
        when(downloader.download(eq("file-1"), eq(temp), eq(1_000L))).thenReturn(100L);
        when(store.markTerminalIfOwned(any(), anyString(), any(), any())).thenReturn(true);
        PassengerEntity passenger = new PassengerEntity();
        passenger.setId(passengerId);
        TelegramConversationEntity conversation = new TelegramConversationEntity();
        conversation.setChatId("42");
        conversation.setLanguage("en");
        when(sessions.open("42")).thenReturn(
                new TelegramSessionService.Session(conversation, passenger));
    }

    @AfterEach
    void cleanup() throws Exception {
        Files.deleteIfExists(temp);
    }

    @Test
    void successfulJobCallsProcessingAndMarksCompleted() {
        when(client.process(temp, MediaJobEntity.Kind.VOICE))
                .thenReturn(new MediaProcessingClient.Result(MediaProcessingClient.Status.OK,
                        "FLIGHT KL1234 16 NOV 2026", null));
        when(results.handle(job, "FLIGHT KL1234 16 NOV 2026"))
                .thenReturn(MediaResultService.Result.COMPLETED);

        assertThat(worker.processOne()).isTrue();

        verify(store).markTerminalIfOwned(eq(jobId), anyString(),
                eq(MediaJobEntity.Status.COMPLETED), eq(null));
        verify(tempStore).delete(temp);
        verify(store).releaseWorkerLease(anyString());
    }

    @Test
    void retryableProcessingFailureRequeuesWithoutMessaging() {
        when(client.process(temp, MediaJobEntity.Kind.VOICE))
                .thenReturn(new MediaProcessingClient.Result(
                        MediaProcessingClient.Status.RETRYABLE, null, "media_unreachable"));

        assertThat(worker.processOne()).isTrue();

        verify(store).requeueIfOwned(eq(jobId), anyString(), any(Instant.class),
                eq("media_unreachable"));
        verify(gateway, never()).sendMessage(anyString(), anyString(), any());
    }

    @Test
    void exhaustedFailureMarksFailedAndNotifies() {
        job.setAttempts(3);
        when(client.process(temp, MediaJobEntity.Kind.VOICE))
                .thenReturn(new MediaProcessingClient.Result(
                        MediaProcessingClient.Status.RETRYABLE, null, "media_unreachable"));

        assertThat(worker.processOne()).isTrue();

        verify(store).markTerminalIfOwned(eq(jobId), anyString(),
                eq(MediaJobEntity.Status.FAILED), eq("media_unreachable"));
        verify(gateway).sendMessage(eq("42"), anyString(), eq(List.of()));
    }

    @Test
    void noSpeechAndUnreadableArePermanentUserVisibleFailures() {
        when(client.process(temp, MediaJobEntity.Kind.VOICE))
                .thenReturn(new MediaProcessingClient.Result(
                        MediaProcessingClient.Status.NO_SPEECH, null, "no_speech"));

        assertThat(worker.processOne()).isTrue();

        verify(store).markTerminalIfOwned(eq(jobId), anyString(),
                eq(MediaJobEntity.Status.FAILED), eq("no_speech"));
        verify(gateway).sendMessage(eq("42"), anyString(), eq(List.of()));
    }

    @Test
    void unreadablePhotoIsAPermanentUserVisibleFailure() {
        job.setKind(MediaJobEntity.Kind.PHOTO);
        when(client.process(temp, MediaJobEntity.Kind.PHOTO))
                .thenReturn(new MediaProcessingClient.Result(
                        MediaProcessingClient.Status.UNREADABLE, null, "unreadable"));

        assertThat(worker.processOne()).isTrue();

        verify(store).markTerminalIfOwned(eq(jobId), anyString(),
                eq(MediaJobEntity.Status.FAILED), eq("unreadable"));
        verify(gateway).sendMessage(eq("42"), anyString(), eq(List.of()));
    }
    @Test
    void doesNothingWhenAnotherWorkerHoldsTheGlobalLease() {
        when(store.acquireWorkerLease(anyString(), anyInt())).thenReturn(false);

        assertThat(worker.processOne()).isFalse();

        verifyNoInteractions(downloader, client, results);
    }
}
