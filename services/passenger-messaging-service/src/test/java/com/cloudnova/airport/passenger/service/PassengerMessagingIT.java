package com.cloudnova.airport.passenger.service;

import com.cloudnova.airport.passenger.domain.ChannelIdentityEntity;
import com.cloudnova.airport.passenger.domain.DeliveryTaskEntity;
import com.cloudnova.airport.passenger.domain.FlightSubscriptionEntity;
import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.domain.ReceivedEventEntity;
import com.cloudnova.airport.passenger.repo.ChannelIdentityRepository;
import com.cloudnova.airport.passenger.repo.DeliveryTaskRepository;
import com.cloudnova.airport.passenger.repo.FlightSubscriptionRepository;
import com.cloudnova.airport.passenger.repo.PassengerRepository;
import com.cloudnova.airport.passenger.repo.ReceivedEventRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Full-stack integration tests against real PostgreSQL (Testcontainers).
 * Skipped automatically when no Docker daemon is available.
 */
@EnabledIfDockerAvailable
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "server.port=${it.passenger.port:18081}",
        "app.internal-token=passenger-test-token",
        "app.jwt-jwk-set-uri=http://localhost:19999/jwks",
        "app.flight-service-base-url=http://localhost:19998",
        "app.delivery.worker-ms=3600000",
        "app.telegram-token-env-var=IT_UNSET_TELEGRAM_BOT_TOKEN"
})
class PassengerMessagingIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    PassengerRepository passengers;

    @Autowired
    ChannelIdentityRepository channels;

    @Autowired
    FlightSubscriptionRepository subscriptions;

    @Autowired
    DeliveryTaskRepository deliveryTasks;

    @Autowired
    ReceivedEventRepository receivedEvents;

    @Autowired
    DeliveryWorker deliveryWorker;

    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    private RestClient rest;

    @org.springframework.beans.factory.annotation.Value("${it.passenger.port:18081}")
    int port;

    @org.junit.jupiter.api.BeforeEach
    void setUpRestClient() {
        rest = RestClient.builder().baseUrl("http://localhost:" + port).build();
    }

    @org.junit.jupiter.api.BeforeEach
    void cleanDatabase() {
        // Test methods share one database; isolate them explicitly.
        deliveryTasks.deleteAll();
        jdbc.update("delete from passengers.subscription_event");
        subscriptions.deleteAll();
        receivedEvents.deleteAll();
        jdbc.update("delete from passengers.telegram_update");
        jdbc.update("delete from passengers.telegram_conversation");
        channels.deleteAll();
        passengers.deleteAll();
    }

    private UUID seedPassengerWithSubscription() {
        PassengerEntity passenger = new PassengerEntity();
        UUID passengerId = UUID.randomUUID();
        passenger.setId(passengerId);
        passenger.setTenantId("ams-demo");
        passenger.setDisplayName("Test Passenger");
        passengers.save(passenger);

        ChannelIdentityEntity channel = new ChannelIdentityEntity();
        channel.setId(UUID.randomUUID());
        channel.setPassengerId(passengerId);
        channel.setChannel(ChannelIdentityEntity.Channel.TELEGRAM);
        channel.setExternalRef("telegram-ref-1");
        channel.setVerified(true);
        channels.save(channel);

        FlightSubscriptionEntity subscription = new FlightSubscriptionEntity();
        subscription.setId(UUID.randomUUID());
        subscription.setPassengerId(passengerId);
        subscription.setTenantId("ams-demo");
        subscription.setProviderId("mock-alpha");
        subscription.setProviderFlightId("AMS-KL1234-20261116");
        subscription.setOperatingFlightNo("KL1234");
        subscription.setScheduledDate(LocalDate.parse("2026-11-16"));
        subscription.setDirection("DEPARTURE");
        subscription.setOccurrenceId(UUID.randomUUID().toString());
        subscriptions.save(subscription);
        return passengerId;
    }

    private String eventPayload() {
        return """
                {
                  "operatingFlightNumber": "KL1234",
                  "direction": "DEPARTURE",
                  "providerId": "mock-alpha",
                  "providerFlightId": "AMS-KL1234-20261116",
                  "scheduledDate": "2026-11-16",
                  "changes": ["gate"],
                  "occurrence": {"status": "DELAYED", "gate": "D12"}
                }
                """;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> postEvent(String eventId, String token) {
        return postEvent(eventId, token, eventPayload());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> postEvent(String eventId, String token, String payload) {
        return rest.post()
                .uri("/internal/flight-events")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Token", token)
                .body(Map.of(
                        "eventId", eventId,
                        "eventType", "FLIGHT_UPDATED",
                        "tenantId", "ams-demo",
                        "payload", payload))
                .retrieve()
                .body(Map.class);
    }

    @Test
    void validEventRoutesToSubscriptionAndDuplicateAddsNoSecondTask() {
        seedPassengerWithSubscription();
        String eventId = UUID.randomUUID().toString();

        Map<String, Object> first = postEvent(eventId, "passenger-test-token");
        assertThat(first.get("accepted")).isEqualTo(true);
        assertThat(first.get("duplicate")).isEqualTo(false);
        assertThat(first.get("routed")).isEqualTo(true);
        assertThat(first.get("quarantined")).isEqualTo(false);
        assertThat(first.get("deliveryTasks")).isEqualTo(1);

        Map<String, Object> second = postEvent(eventId, "passenger-test-token");
        assertThat(second.get("accepted")).isEqualTo(true);
        assertThat(second.get("duplicate")).isEqualTo(true);

        List<DeliveryTaskEntity> tasks = deliveryTasks.findAll().stream()
                .filter(t -> t.getEventId().equals(UUID.fromString(eventId)))
                .toList();
        assertThat(tasks).hasSize(1);
        assertThat(tasks.get(0).getChannel()).isEqualTo("TELEGRAM");
        assertThat(tasks.get(0).getMessage()).contains("KL1234");
    }

    @Test
    void eventMissingRoutingFieldsIsQuarantinedAndCreatesNoDeliveries() {
        seedPassengerWithSubscription();
        String eventId = UUID.randomUUID().toString();
        String unroutable = """
                {"operatingFlightNumber": "KL1234", "occurrence": {"status": "DELAYED"}}
                """;

        Map<String, Object> response = postEvent(eventId, "passenger-test-token", unroutable);
        assertThat(response.get("accepted")).isEqualTo(true);
        assertThat(response.get("duplicate")).isEqualTo(false);
        assertThat(response.get("routed")).isEqualTo(false);
        assertThat(response.get("quarantined")).isEqualTo(true);
        assertThat(response.get("deliveryTasks")).isEqualTo(0);

        ReceivedEventEntity stored = receivedEvents.findById(UUID.fromString(eventId)).orElseThrow();
        assertThat(stored.isQuarantined()).isTrue();
        assertThat(stored.getQuarantineReason())
                .contains("missing routing fields", "providerId", "providerFlightId", "scheduledDate");

        assertThat(deliveryTasks.findAll().stream()
                .filter(t -> t.getEventId().equals(UUID.fromString(eventId))))
                .isEmpty();

        Map<String, Object> again = postEvent(eventId, "passenger-test-token", unroutable);
        assertThat(again.get("duplicate")).isEqualTo(true);
        assertThat(deliveryTasks.findAll().stream()
                .filter(t -> t.getEventId().equals(UUID.fromString(eventId))))
                .isEmpty();
    }

    @Test
    void ingestRequiresInternalServiceToken() {
        assertThatThrownBy(() -> postEvent(UUID.randomUUID().toString(), "wrong-token"))
                .isInstanceOf(RestClientResponseException.class)
                .satisfies(e -> assertThat(
                        ((RestClientResponseException) e).getStatusCode().value()).isEqualTo(403));
    }

    @Test
    void duplicateSubscriptionRowIsRejectedByUniqueConstraint() {
        UUID passengerId = seedPassengerWithSubscription();
        FlightSubscriptionEntity duplicate = new FlightSubscriptionEntity();
        duplicate.setId(UUID.randomUUID());
        duplicate.setPassengerId(passengerId);
        duplicate.setTenantId("ams-demo");
        duplicate.setProviderId("mock-alpha");
        duplicate.setProviderFlightId("AMS-KL1234-20261116");
        duplicate.setOperatingFlightNo("KL1234");
        duplicate.setScheduledDate(LocalDate.parse("2026-11-16"));
        duplicate.setDirection("DEPARTURE");
        duplicate.setOccurrenceId(UUID.randomUUID().toString());
        assertThatThrownBy(() -> subscriptions.saveAndFlush(duplicate))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void unconfiguredChannelIsDeferredNotSent() {
        seedPassengerWithSubscription();
        String eventId = UUID.randomUUID().toString();
        postEvent(eventId, "passenger-test-token");

        deliveryWorker.processBatch(10);

        DeliveryTaskEntity task = deliveryTasks.findAll().stream()
                .filter(t -> t.getEventId().equals(UUID.fromString(eventId)))
                .findFirst().orElseThrow();
        // Phase 1: Telegram is unconfigured, so the task is deferred with
        // backoff and never sent. No message reaches a real user.
        assertThat(task.getDeliveredAt()).isNull();
        assertThat(task.getAttempts()).isEqualTo(1);
        assertThat(task.getLastError()).contains("not configured");
    }
}
