package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.domain.ChannelIdentityEntity;
import com.cloudnova.airport.passenger.domain.DeliveryTaskEntity;
import com.cloudnova.airport.passenger.domain.FlightSubscriptionEntity;
import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.repo.ChannelIdentityRepository;
import com.cloudnova.airport.passenger.repo.DeliveryTaskRepository;
import com.cloudnova.airport.passenger.repo.FlightSubscriptionRepository;
import com.cloudnova.airport.passenger.repo.PassengerRepository;
import com.cloudnova.airport.passenger.repo.ReceivedEventRepository;
import com.cloudnova.airport.passenger.service.NotificationIngestService;
import com.cloudnova.airport.passenger.service.SubscriptionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real-PostgreSQL checks for the Telegram state store, unsubscribe semantics
 * and the clearly-labelled simulated notification. No network calls.
 */
@EnabledIfDockerAvailable
@SpringBootTest(properties = {
        "app.internal-token=passenger-test-token",
        "app.jwt-jwk-set-uri=http://localhost:19999/jwks",
        "app.flight-service-base-url=http://localhost:19998",
        "app.delivery.worker-ms=3600000",
        "app.telegram-token-env-var=IT_UNSET_TELEGRAM_BOT_TOKEN",
        "app.telegram.enabled=false",
        "app.telegram.simulated-label=SIMULATED TEST NOTIFICATION"
})
class TelegramPersistenceIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine"));

    @Autowired TelegramStateStore state;
    @Autowired TelegramSessionService sessions;
    @Autowired SubscriptionService subscriptionService;
    @Autowired NotificationIngestService ingest;
    @Autowired PassengerRepository passengers;
    @Autowired ChannelIdentityRepository channels;
    @Autowired FlightSubscriptionRepository subscriptions;
    @Autowired DeliveryTaskRepository deliveryTasks;
    @Autowired ReceivedEventRepository receivedEvents;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        deliveryTasks.deleteAll();
        jdbc.update("delete from passengers.subscription_event");
        subscriptions.deleteAll();
        receivedEvents.deleteAll();
        jdbc.update("delete from passengers.telegram_update");
        jdbc.update("delete from passengers.telegram_conversation");
        jdbc.update("delete from passengers.telegram_poll_state");
        channels.deleteAll();
        passengers.deleteAll();
    }

    @Test
    void startIsIdempotentForSameChat() {
        var first = sessions.start("77", "Ada");
        var second = sessions.start("77", "Ada");

        assertThat(second.passenger().getId()).isEqualTo(first.passenger().getId());
        assertThat(second.conversation().getState()).isEqualTo("AWAIT_LANGUAGE");
        assertThat(jdbc.queryForObject(
                "select count(*) from passengers.channel_identity where external_ref = '77'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void leaseIsExclusiveAndOffsetSurvives() {
        assertThat(state.acquireLease("bot-a", "owner-1", 60)).contains(0L);
        assertThat(state.acquireLease("bot-a", "owner-2", 60)).isEmpty();
        assertThat(state.acquireLease("bot-a", "owner-1", 60)).contains(0L);

        state.markProcessed(100, "42", "ok");
        state.advance("bot-a", 101);
        assertThat(state.isProcessed(100)).isTrue();
        assertThat(state.isProcessed(101)).isFalse();
        assertThat(state.nextUpdateId("bot-a")).contains(101L);
    }

    @Test
    void stopCancelsSubscriptionDeletesPendingAndStopsRouting() {
        Seed seed = seed();

        assertThat(subscriptionService.cancel(seed.passengerId, seed.subscriptionId)).isTrue();
        assertThat(subscriptions.findById(seed.subscriptionId).orElseThrow().getCancelledAt()).isNotNull();
        assertThat(deliveryTasks.count()).isZero();

        var result = ingest.ingest(UUID.randomUUID(), "ams-demo", event(seed));
        assertThat(result.deliveryTasks()).isZero();
    }

    @Test
    void simulatedNotificationIsLabelledAndUsesAirportTimezone() {
        Seed seed = seed();

        var result = ingest.ingest(UUID.randomUUID(), "ams-demo", event(seed));

        assertThat(result.deliveryTasks()).isEqualTo(1);
        DeliveryTaskEntity task = deliveryTasks.findAll().stream()
                .filter(t -> !"old".equals(t.getMessage()))
                .findFirst()
                .orElseThrow();
        assertThat(task.getMessage()).startsWith("SIMULATED TEST NOTIFICATION");
        assertThat(task.getMessage()).contains("KL1234 DEPARTURE");
        assertThat(task.getMessage()).contains("Europe/Amsterdam");
        assertThat(task.getMessage()).contains("Gate: D12");
    }

    private Seed seed() {
        PassengerEntity passenger = new PassengerEntity();
        UUID passengerId = UUID.randomUUID();
        passenger.setId(passengerId);
        passenger.setTenantId("ams-demo");
        passengers.save(passenger);

        ChannelIdentityEntity channel = new ChannelIdentityEntity();
        channel.setId(UUID.randomUUID());
        channel.setPassengerId(passengerId);
        channel.setChannel(ChannelIdentityEntity.Channel.TELEGRAM);
        channel.setExternalRef("42");
        channel.setVerified(true);
        channels.save(channel);

        FlightSubscriptionEntity subscription = new FlightSubscriptionEntity();
        UUID subscriptionId = UUID.randomUUID();
        subscription.setId(subscriptionId);
        subscription.setPassengerId(passengerId);
        subscription.setTenantId("ams-demo");
        subscription.setProviderId("mock-alpha");
        subscription.setProviderFlightId("AMS-KL1234-20261116");
        subscription.setOperatingFlightNo("KL1234");
        subscription.setScheduledDate(LocalDate.parse("2026-11-16"));
        subscription.setDirection("DEPARTURE");
        subscription.setOccurrenceId(UUID.randomUUID().toString());
        subscriptions.save(subscription);

        DeliveryTaskEntity task = new DeliveryTaskEntity();
        task.setId(UUID.randomUUID());
        task.setEventId(UUID.randomUUID());
        task.setSubscriptionId(subscriptionId);
        task.setChannel("TELEGRAM");
        task.setMessage("old");
        task.setAttempts(0);
        task.setNextAttemptAt(Instant.now());
        deliveryTasks.save(task);

        return new Seed(passengerId, subscriptionId);
    }

    private tools.jackson.databind.JsonNode event(Seed seed) {
        String json = """
                {
                  "eventId": "00000000-0000-0000-0000-000000000001",
                  "tenantId": "ams-demo",
                  "providerId": "mock-alpha",
                  "providerFlightId": "AMS-KL1234-20261116",
                  "scheduledDate": "2026-11-16",
                  "direction": "DEPARTURE",
                  "operatingFlightNumber": "KL1234",
                  "changes": ["gate"],
                  "occurrence": {
                    "status": "BOARDING",
                    "terminal": "1",
                    "gate": "D12",
                    "direction": "DEPARTURE",
                    "times": {"OFFBLOCK": {"scheduled": "2026-11-16T08:35:00Z"}}
                  }
                }
                """;
        return JsonMapper.builder().build().readTree(json);
    }

    private record Seed(UUID passengerId, UUID subscriptionId) {
    }
}
