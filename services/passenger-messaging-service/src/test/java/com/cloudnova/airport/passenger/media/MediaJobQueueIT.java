package com.cloudnova.airport.passenger.media;

import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.repo.MediaJobRepository;
import com.cloudnova.airport.passenger.repo.MediaJobStore;
import com.cloudnova.airport.passenger.repo.PassengerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.springframework.dao.DataIntegrityViolationException;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfDockerAvailable
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "app.jwt-jwk-set-uri=http://localhost:19999/jwks",
        "app.media.enabled=false"
})
class MediaJobQueueIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    MediaJobStore store;

    @Autowired
    MediaJobRepository jobs;

    @Autowired
    PassengerRepository passengers;

    private UUID passengerId;

    @BeforeEach
    void clean() {
        jobs.deleteAll();
        passengerId = UUID.randomUUID();
        PassengerEntity passenger = new PassengerEntity();
        passenger.setId(passengerId);
        passenger.setTenantId("ams-demo");
        passenger.setLanguage("en");
        passengers.save(passenger);
    }

    @Test
    void globalLeaseIsExclusiveAndExpires() {
        assertThat(store.acquireWorkerLease("worker-a", 60)).isTrue();
        assertThat(store.acquireWorkerLease("worker-b", 60)).isFalse();
        store.releaseWorkerLease("worker-a");
        assertThat(store.acquireWorkerLease("worker-b", 60)).isTrue();
        store.releaseWorkerLease("worker-b");
    }

    @Test
    void claimIsOneAtATimeAndRequeueClearsTheLease() {
        MediaJobEntity job = job(1001);
        jobs.saveAndFlush(job);

        var claimed = store.claimNext("worker-a", 60);
        assertThat(claimed).contains(job.getId());
        MediaJobEntity processing = jobs.findById(job.getId()).orElseThrow();
        assertThat(processing.getStatus()).isEqualTo(MediaJobEntity.Status.PROCESSING);
        assertThat(processing.getAttempts()).isEqualTo(1);
        assertThat(store.claimNext("worker-a", 60)).isEmpty();

        assertThat(store.requeueIfOwned(job.getId(), "worker-a",
                Instant.now().minusSeconds(1), "retry")).isTrue();
        assertThat(jobs.findById(job.getId()).orElseThrow().getStatus())
                .isEqualTo(MediaJobEntity.Status.QUEUED);
        assertThat(store.claimNext("worker-b", 60)).contains(job.getId());
    }

    @Test
    void cancellationWinsOverAConcurrentWorkerResult() {
        MediaJobEntity job = job(1002);
        jobs.saveAndFlush(job);
        store.claimNext("worker-a", 60);

        assertThat(store.cancelForChat("42")).isEqualTo(1);
        assertThat(store.markTerminalIfOwned(job.getId(), "worker-a",
                MediaJobEntity.Status.COMPLETED, null)).isFalse();
        assertThat(jobs.findById(job.getId()).orElseThrow().getStatus())
                .isEqualTo(MediaJobEntity.Status.CANCELLED);
    }

    @Test
    void duplicateUpdateKindIsRejected() {
        jobs.saveAndFlush(job(1003));
        assertThatThrownBy(() -> jobs.saveAndFlush(job(1003)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private MediaJobEntity job(long updateId) {
        MediaJobEntity job = new MediaJobEntity();
        job.setId(UUID.randomUUID());
        job.setPassengerId(passengerId);
        job.setChatId("42");
        job.setTelegramUpdateId(updateId);
        job.setKind(MediaJobEntity.Kind.VOICE);
        job.setFileId("file-" + updateId);
        job.setStatus(MediaJobEntity.Status.QUEUED);
        job.setNextAttemptAt(Instant.now().minusSeconds(1));
        job.setConversationVersion(1);
        return job;
    }
}
