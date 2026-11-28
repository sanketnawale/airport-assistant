package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence;
import com.cloudnova.airport.contracts.flight.FieldValue;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import com.cloudnova.airport.contracts.flight.SnapshotType;
import com.cloudnova.airport.flight.domain.FlightOccurrenceEntity;
import com.cloudnova.airport.flight.domain.TrackingJobEntity;
import com.cloudnova.airport.flight.repo.FlightOccurrenceRepository;
import com.cloudnova.airport.flight.repo.OutboxEventRepository;
import com.cloudnova.airport.flight.repo.TrackingJobRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full-stack integration tests against real PostgreSQL (Testcontainers).
 * Skipped automatically when no Docker daemon is available.
 */
@EnabledIfDockerAvailable
@org.springframework.test.context.ActiveProfiles("mocksource")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "server.port=${it.flight.port:18080}",
        "app.internal-token=integration-test-token",
        "app.tracking.scheduler-ms=3600000",
        "app.relay.endpoint=",
        "app.providers.mock-alpha.enabled=true",
        "app.providers.mock-alpha.base-url=http://localhost:${it.flight.port:18080}/mock/alpha/v1",
        "app.providers.mock-bravo.enabled=true",
        "app.providers.mock-bravo.base-url=http://localhost:${it.flight.port:18080}/mock/bravo/v1",
        "app.providers.flaky.enabled=true",
        "app.providers.flaky.base-url=http://localhost:18099/v1",
        "app.providers.flaky.tenant-id=ams-demo",
        "app.providers.flaky.timezone=Europe/Amsterdam",
        "app.providers.flaky.trusted-hosts[0]=localhost",
        "app.providers.flaky.aliases.airportIata=AMS",
        "app.providers.flaky.aliases.providerFlightId=id",
        "app.providers.flaky.aliases.operatingFlightNumber=flightno",
        "app.providers.flaky.aliases.direction=dir",
        "app.providers.flaky.aliases.sourceStatus=status",
        "app.providers.flaky.aliases.sourceUpdatedAt=updated",
        "app.providers.flaky.aliases.[event.OFFBLOCK.scheduled]=std",
        "app.providers.flaky.statuses.SCH=SCHEDULED",
        "app.providers.flaky.departure-token=DEPARTURE",
        "app.providers.flaky.arrival-token=ARRIVAL"
})
class FlightServiceIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    TrackingJobRepository trackingJobs;

    @Autowired
    FlightOccurrenceRepository occurrences;

    @Autowired
    OutboxEventRepository outbox;

    @Autowired
    OccurrenceService occurrenceService;

    @Autowired
    TrackingScheduler scheduler;

    @Autowired
    CanonicalCodec codec;

    @Autowired
    com.cloudnova.airport.flight.config.FlightProperties flightProperties;

    @org.junit.jupiter.api.BeforeEach
    void cleanDatabase() {
        // All methods share one database and one context; isolate them.
        outbox.deleteAll();
        trackingJobs.deleteAll();
        occurrences.deleteAll();
        FLAKY_CALLS.set(0);
    }

    @Test
    void internalTokenIsBoundFromConfiguration() {
        assertThat(flightProperties.getInternalToken()).isEqualTo("integration-test-token");
    }

    private RestClient rest;

    @org.springframework.beans.factory.annotation.Value("${it.flight.port:18080}")
    int port;

    @org.junit.jupiter.api.BeforeEach
    void setUpRestClient() {
        rest = RestClient.builder().baseUrl("http://localhost:" + port).build();
    }

    private static HttpServer flakySource;
    private static final AtomicInteger FLAKY_CALLS = new AtomicInteger();
    private static final String ALPHA_FIXTURE = """
            {
              "nextCursor": null,
              "flights": [
                {
                  "id": "AMS-KL1234-20261116",
                  "flightno": "KL 1234",
                  "airlineIata": "KL",
                  "dir": "DEPARTURE",
                  "dest": "BCN",
                  "destIcao": "LEBL",
                  "std": "2026-11-16T09:35:00",
                  "etd": "2026-11-16T09:41:00",
                  "atd": null,
                  "status": "SCH",
                  "terminal": "1",
                  "gate": "D12",
                  "checkin": "2A",
                  "updated": "2026-11-14T10:00:00Z"
                }
              ]
            }
            """;

    @BeforeAll
    static void startFlakySource() throws Exception {
        flakySource = HttpServer.create(new InetSocketAddress(18099), 0);
        flakySource.createContext("/v1/flights", exchange -> {
            int call = FLAKY_CALLS.incrementAndGet();
            if (call == 1) {
                byte[] body = ALPHA_FIXTURE.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } else {
                exchange.getResponseHeaders().set("Retry-After", "30");
                exchange.sendResponseHeaders(429, -1);
            }
            exchange.close();
        });
        flakySource.start();
    }

    @AfterAll
    static void stopFlakySource() {
        if (flakySource != null) {
            flakySource.stop(0);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> subscribe(String tenantId, String providerId, String flight,
                                          String date, String direction) {
        return rest.post()
                .uri("/internal/subscriptions")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Token", "integration-test-token")
                .body(Map.of(
                        "tenantId", tenantId,
                        "providerId", providerId,
                        "operatingFlightNumber", flight,
                        "scheduledDate", date,
                        "direction", direction))
                .retrieve()
                .body(Map.class);
    }

    @Test
    void subscribeIsIdempotentWithOneSharedTrackingJob() {
        Map<String, Object> first = subscribe("ams-demo", "mock-alpha", "KL1234",
                "2026-11-16", "DEPARTURE");
        for (int i = 0; i < 9; i++) {
            Map<String, Object> again = subscribe("ams-demo", "mock-alpha", "KL1234",
                    "2026-11-16", "DEPARTURE");
            assertThat(again.get("occurrenceId")).isEqualTo(first.get("occurrenceId"));
            assertThat(again.get("trackingJobId")).isEqualTo(first.get("trackingJobId"));
        }
        UUID occurrenceId = UUID.fromString(first.get("occurrenceId").toString());
        List<TrackingJobEntity> jobs = trackingJobs.findAll().stream()
                .filter(j -> j.getOccurrenceId().equals(occurrenceId))
                .toList();
        assertThat(jobs).hasSize(1);
    }

    @Test
    void subscribeSnapshotCarriesCanonicalProviderFlightId() {
        Map<String, Object> response = subscribe("ams-demo", "mock-alpha", "KL1234",
                "2026-11-16", "DEPARTURE");

        assertThat(String.valueOf(response.get("snapshot")))
                .contains("\"providerFlightId\":\"AMS-KL1234-20261116\"");
    }

    @Test
    void mockGateControlChangesOnlyTheServedFixture() {
        String uri = "/mock/alpha/v1/flights/AMS-KL1234-20261116";
        try {
            rest.post()
                    .uri(uri + "/gate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("gate", "D14"))
                    .retrieve()
                    .toBodilessEntity();

            assertThat(rest.get().uri(uri).retrieve().body(String.class))
                    .contains("\"gate\":\"D14\"");
            assertThat(rest.get().uri("/mock/alpha/v1/flights").retrieve().body(String.class))
                    .contains("\"gate\":\"D14\"");
        } finally {
            rest.delete().uri(uri + "/gate").retrieve().toBodilessEntity();
        }

        assertThat(rest.get().uri(uri).retrieve().body(String.class))
                .contains("\"gate\":\"D12\"");
    }

    @Test
    void subscribeStoresOnlyTheRequestedFlightAndOneTrackingJob() {
        // The mock alpha feed contains KL1234, KL1235 and U24098 for this date.
        subscribe("ams-demo", "mock-alpha", "KL1234", "2026-11-16", "DEPARTURE");

        assertThat(occurrences.count()).isEqualTo(1);
        assertThat(trackingJobs.count()).isEqualTo(1);
        FlightOccurrenceEntity only = occurrences.findAll().get(0);
        assertThat(only.getOperatingFlightNo()).isEqualTo("KL1234");
        assertThat(only.getScheduledDate().toString()).isEqualTo("2026-11-16");
        assertThat(only.getDirection()).isEqualTo(FlightOccurrenceEntity.Direction.DEPARTURE);
        assertThat(trackingJobs.findByOccurrenceId(only.getId())).isPresent();
    }

    @Test
    void subscribeReusesAnAlreadyExistingOccurrenceAndCreatesItsJob() {
        // Reproduces the 23505 scenario: the canonical row already exists
        // (e.g. created by an earlier smoke run). Subscribe must find it by the
        // unique identity and reuse it rather than attempt a duplicate insert.
        FlightOccurrenceEntity existing = new FlightOccurrenceEntity();
        existing.setId(UUID.randomUUID());
        existing.setTenantId("ams-demo");
        existing.setProviderId("mock-alpha");
        existing.setProviderFlightId("AMS-KL1234-20261116");
        existing.setScheduledDate(LocalDate.parse("2026-11-16"));
        existing.setDirection(FlightOccurrenceEntity.Direction.DEPARTURE);
        existing.setOperatingFlightNo("KL1234");
        existing.setAirportIata("AMS");
        existing.setAirportTimezone("Europe/Amsterdam");
        existing.setTimesJson("{}");
        existing.setCodesharesJson("[]");
        existing.setLastChanges("[]");
        existing.setStatus("SCHEDULED");
        existing.setSourceStatusState("PRESENT");
        existing.setRetrievedAt(Instant.now().minusSeconds(60));
        existing.setFreshness(FlightOccurrenceEntity.Freshness.CURRENT);
        existing.setGate("D12");
        occurrences.saveAndFlush(existing);

        Map<String, Object> response = subscribe("ams-demo", "mock-alpha", "KL1234",
                "2026-11-16", "DEPARTURE");

        assertThat(response.get("occurrenceId")).isEqualTo(existing.getId().toString());
        assertThat(occurrences.count()).isEqualTo(1);
        assertThat(trackingJobs.count()).isEqualTo(1);
        assertThat(occurrences.findById(existing.getId()).orElseThrow().getGate())
                .isEqualTo("D12");
    }

    @Test
    void subscribeRejectsATenantTheProviderIsNotConfiguredFor() {
        HttpClientErrorException error = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> subscribe("ams-other", "mock-alpha", "KL1234", "2026-11-16", "DEPARTURE"),
                HttpClientErrorException.class);

        assertThat(error.getStatusCode().value()).isEqualTo(403);
        assertThat(error.getResponseBodyAsString()).contains("\"status\":403");
        assertThat(occurrences.count()).isZero();
        assertThat(trackingJobs.count()).isZero();
    }

    @Test
    void concurrentSubscribesCreateExactlyOneOccurrenceAndOneJob() throws Exception {
        int workers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Map<String, Object>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return subscribe("ams-demo", "mock-alpha", "KL1234", "2026-11-16", "DEPARTURE");
                }));
            }
            start.countDown();

            Map<String, Object> first = futures.get(0).get(30, TimeUnit.SECONDS);
            for (Future<Map<String, Object>> future : futures) {
                Map<String, Object> response = future.get(30, TimeUnit.SECONDS);
                assertThat(response.get("occurrenceId")).isEqualTo(first.get("occurrenceId"));
                assertThat(response.get("trackingJobId")).isEqualTo(first.get("trackingJobId"));
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(occurrences.count()).isEqualTo(1);
        assertThat(trackingJobs.count()).isEqualTo(1);
    }

    @Test
    void leaseExpiryIsRecoveredAndActiveLeasesAreNotStolen() {
        Map<String, Object> sub = subscribe("ams-demo", "mock-alpha", "KL1235",
                "2026-11-16", "ARRIVAL");
        UUID jobId = UUID.fromString(sub.get("trackingJobId").toString());
        TrackingJobEntity job = trackingJobs.findById(jobId).orElseThrow();

        // An unexpired foreign lease must not be stolen.
        job.setNextPollAt(Instant.now().minusSeconds(10));
        job.setLeaseOwner("other-worker");
        job.setLeaseExpiresAt(Instant.now().plusSeconds(300));
        trackingJobs.save(job);
        scheduler.processBatch();
        TrackingJobEntity after = trackingJobs.findById(jobId).orElseThrow();
        assertThat(after.getLeaseOwner()).isEqualTo("other-worker");

        // An expired foreign lease must be recoverable.
        job.setLeaseExpiresAt(Instant.now().minusSeconds(1));
        trackingJobs.save(job);
        scheduler.processBatch();
        after = trackingJobs.findById(jobId).orElseThrow();
        assertThat(after.getLeaseOwner()).isNull();
        assertThat(after.getNextPollAt()).isAfter(Instant.now().minusSeconds(5));
    }

    @Test
    void outboxIsTransactionalWithChangeAndMetadataOnlyUpdatesWriteNothing() {
        Map<String, Object> sub = subscribe("ams-demo", "mock-alpha", "KL1234",
                "2026-11-16", "DEPARTURE");
        UUID occurrenceId = UUID.fromString(sub.get("occurrenceId").toString());
        assertThat(outbox.count()).isZero();

        FlightOccurrenceEntity entity = occurrences.findById(occurrenceId).orElseThrow();
        CanonicalFlightOccurrence current = codec.toCanonical(entity);
        // Simulate a source change: gate moves from D12 to D14.
        CanonicalFlightOccurrence changed = new CanonicalFlightOccurrence(
                current.tenantId(), current.identity(), current.providerFlightId(), current.operating(),
                current.marketingCodeshares(), current.direction(), current.airportIata(),
                current.airportIcao(), current.originIata(), current.destinationIata(),
                current.originIcao(), current.destinationIcao(), current.airportTimezone(),
                current.times(), current.terminal(),
                FieldValue.present("D14"), current.checkInArea(), current.baggageBelt(),
                current.status(), current.sourceStatus(), current.sourceUpdatedAt(),
                current.retrievedAt(), current.freshness());
        var applied = occurrenceService.apply(occurrenceId,
                new NormalisationResult(changed, SnapshotType.FULL, List.of()));
        assertThat(applied.changes()).contains("gate");
        assertThat(outbox.count()).isEqualTo(1);

        // Re-applying the same snapshot is metadata-only: no new event.
        occurrenceService.apply(occurrenceId,
                new NormalisationResult(changed, SnapshotType.FULL, List.of()));
        assertThat(outbox.count()).isEqualTo(1);
    }

    @Test
    void outboxPayloadNestsGateUnderOccurrence() {
        Map<String, Object> sub = subscribe("ams-demo", "mock-alpha", "KL1234",
                "2026-11-16", "DEPARTURE");
        UUID occurrenceId = UUID.fromString(sub.get("occurrenceId").toString());

        FlightOccurrenceEntity entity = occurrences.findById(occurrenceId).orElseThrow();
        CanonicalFlightOccurrence current = codec.toCanonical(entity);
        CanonicalFlightOccurrence changed = new CanonicalFlightOccurrence(
                current.tenantId(), current.identity(), current.providerFlightId(), current.operating(),
                current.marketingCodeshares(), current.direction(), current.airportIata(),
                current.airportIcao(), current.originIata(), current.destinationIata(),
                current.originIcao(), current.destinationIcao(), current.airportTimezone(),
                current.times(), current.terminal(),
                FieldValue.present("D14"), current.checkInArea(), current.baggageBelt(),
                current.status(), current.sourceStatus(), current.sourceUpdatedAt(),
                current.retrievedAt(), current.freshness());
        occurrenceService.apply(occurrenceId,
                new NormalisationResult(changed, SnapshotType.FULL, List.of()));

        var event = outbox.findAll().get(0);
        var payload = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(event.getPayload());
        assertThat(payload.path("changes").toString()).contains("\"gate\"");
        assertThat(payload.path("occurrence").path("gate").asString()).isEqualTo("D14");
        assertThat(payload.path("gate").isMissingNode()).isTrue();
    }

    @Test
    void quotaResponseKeepsLastKnownDataAndMarksRetrievalFailed() {
        Map<String, Object> sub = subscribe("ams-demo", "flaky", "KL1234",
                "2026-11-16", "DEPARTURE");
        UUID occurrenceId = UUID.fromString(sub.get("occurrenceId").toString());
        UUID jobId = UUID.fromString(sub.get("trackingJobId").toString());

        // Next poll: the flaky source now answers 429.
        TrackingJobEntity job = trackingJobs.findById(jobId).orElseThrow();
        job.setNextPollAt(Instant.now());
        trackingJobs.save(job);
        scheduler.processBatch();

        FlightOccurrenceEntity after = occurrences.findById(occurrenceId).orElseThrow();
        // Last-known data survives a failed retrieval.
        assertThat(after.getProviderFlightId()).isEqualTo("AMS-KL1234-20261116");
        assertThat(after.getFreshness()).isEqualTo(FlightOccurrenceEntity.Freshness.RETRIEVAL_FAILED);
        assertThat(after.getRetrievalFailedAt()).isNotNull();

        TrackingJobEntity jobAfter = trackingJobs.findById(jobId).orElseThrow();
        assertThat(jobAfter.getLastError()).isEqualTo("quota");
        assertThat(jobAfter.getAttemptCount()).isEqualTo(1);
        assertThat(jobAfter.getNextPollAt()).isAfterOrEqualTo(Instant.now().plusSeconds(29));
    }

    @Test
    void internalFlightListIsTokenProtectedAndTenantScoped() {
        subscribe("ams-demo", "mock-alpha", "KL1234", "2026-11-16", "DEPARTURE");

        String body = rest.get()
                .uri(uri -> uri.path("/internal/flights")
                        .queryParam("tenantId", "ams-demo")
                        .queryParam("limit", "10")
                        .build())
                .header("X-Internal-Token", "integration-test-token")
                .retrieve()
                .body(String.class);

        assertThat(body).contains("KL1234").contains("DEPARTURE").contains("D12");

        String otherTenant = rest.get()
                .uri(uri -> uri.path("/internal/flights")
                        .queryParam("tenantId", "rtm-demo")
                        .build())
                .header("X-Internal-Token", "integration-test-token")
                .retrieve()
                .body(String.class);
        assertThat(otherTenant).doesNotContain("KL1234");

        HttpClientErrorException error = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> rest.get()
                        .uri(uri -> uri.path("/internal/flights")
                                .queryParam("tenantId", "ams-demo")
                                .build())
                        .retrieve()
                        .body(String.class),
                HttpClientErrorException.class);
        assertThat(error.getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void internalEndpointRejectsRequestsWithoutServiceToken() {
        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.client.RestClientResponseException.class,
                () -> rest.post()
                        .uri("/internal/subscriptions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("tenantId", "ams-demo", "providerId", "mock-alpha",
                                "operatingFlightNumber", "KL1234", "scheduledDate", "2026-11-16",
                                "direction", "DEPARTURE"))
                        .retrieve()
                        .body(Map.class));
    }

    @Autowired
    org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Autowired
    SubscriptionCoordinator coordinator;

    private org.springframework.transaction.support.TransactionTemplate tx() {
        return new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    }

    @Test
    void twoWorkersCannotAcquireTheSameLeaseAndStaleOwnerCannotReleaseOrRenew() {
        Map<String, Object> sub = subscribe("ams-demo", "mock-alpha", "KL1234",
                "2026-11-16", "DEPARTURE");
        UUID jobId = UUID.fromString(sub.get("trackingJobId").toString());

        Instant now = Instant.now();
        TrackingJobEntity job = trackingJobs.findById(jobId).orElseThrow();
        job.setLeaseOwner(null);
        job.setLeaseExpiresAt(null);
        job.setNextPollAt(now.minusSeconds(5));
        trackingJobs.save(job);

        Integer first = tx().execute(s -> trackingJobs.acquireLeases(
                List.of(jobId), "worker-A", now.plusSeconds(60), now));
        Integer second = tx().execute(s -> trackingJobs.acquireLeases(
                List.of(jobId), "worker-B", now.plusSeconds(120), now));
        assertThat(first).isEqualTo(1);
        assertThat(second).isZero();
        assertThat(trackingJobs.findById(jobId).orElseThrow().getLeaseOwner()).isEqualTo("worker-A");

        // Lease expires: the second worker may take over, the stale owner may not.
        TrackingJobEntity expired = trackingJobs.findById(jobId).orElseThrow();
        expired.setLeaseExpiresAt(now.minusSeconds(1));
        trackingJobs.save(expired);
        Integer takeover = tx().execute(s -> trackingJobs.acquireLeases(
                List.of(jobId), "worker-B", now.plusSeconds(300), now));
        Integer staleRelease = tx().execute(s -> trackingJobs.releaseLeases(
                List.of(jobId), "worker-A", now));
        Integer staleRenew = tx().execute(s -> trackingJobs.renewLease(
                jobId, "worker-A", now.plusSeconds(600), now));
        assertThat(takeover).isEqualTo(1);
        assertThat(staleRelease).isZero();
        assertThat(staleRenew).isZero();
        assertThat(trackingJobs.findById(jobId).orElseThrow().getLeaseOwner()).isEqualTo("worker-B");
    }

    @Test
    void staleWorkerCannotOverwriteDataAfterAnotherWorkerTookTheLease() {
        Map<String, Object> sub = subscribe("ams-demo", "mock-alpha", "KL1234",
                "2026-11-16", "DEPARTURE");
        UUID occurrenceId = UUID.fromString(sub.get("occurrenceId").toString());
        UUID jobId = UUID.fromString(sub.get("trackingJobId").toString());

        FlightOccurrenceEntity entity = occurrences.findById(occurrenceId).orElseThrow();
        entity.setGate("D99");
        occurrences.save(entity);

        TrackingJobEntity job = trackingJobs.findById(jobId).orElseThrow();
        job.setLeaseOwner("worker-B");
        job.setLeaseExpiresAt(Instant.now().plusSeconds(300));
        trackingJobs.save(job);

        // worker-A still believes it owns the job, but the lease belongs to B:
        // its source snapshot must be discarded.
        coordinator.pollTrackingJob(job, "worker-A");
        assertThat(occurrences.findById(occurrenceId).orElseThrow().getGate()).isEqualTo("D99");

        // The actual lease owner applies the source snapshot.
        coordinator.pollTrackingJob(job, "worker-B");
        assertThat(occurrences.findById(occurrenceId).orElseThrow().getGate()).isEqualTo("D12");
    }

    @Test
    void rollbackRevertsDataAndOutboxTogether() {
        Map<String, Object> sub = subscribe("ams-demo", "mock-alpha", "KL1234",
                "2026-11-16", "DEPARTURE");
        UUID occurrenceId = UUID.fromString(sub.get("occurrenceId").toString());

        FlightOccurrenceEntity entity = occurrences.findById(occurrenceId).orElseThrow();
        CanonicalFlightOccurrence current = codec.toCanonical(entity);
        CanonicalFlightOccurrence changed = new CanonicalFlightOccurrence(
                current.tenantId(), current.identity(), current.providerFlightId(), current.operating(),
                current.marketingCodeshares(), current.direction(), current.airportIata(),
                current.airportIcao(), current.originIata(), current.destinationIata(),
                current.originIcao(), current.destinationIcao(), current.airportTimezone(),
                current.times(), current.terminal(),
                FieldValue.present("D77"), current.checkInArea(), current.baggageBelt(),
                current.status(), current.sourceStatus(), current.sourceUpdatedAt(),
                current.retrievedAt(), current.freshness());
        String gateBefore = entity.getGate();
        long outboxBefore = outbox.count();

        tx().executeWithoutResult(status -> {
            occurrenceService.apply(occurrenceId,
                    new NormalisationResult(changed, SnapshotType.FULL, List.of()));
            status.setRollbackOnly();
        });

        assertThat(occurrences.findById(occurrenceId).orElseThrow().getGate()).isEqualTo(gateBefore);
        assertThat(outbox.count()).isEqualTo(outboxBefore);
    }
}
