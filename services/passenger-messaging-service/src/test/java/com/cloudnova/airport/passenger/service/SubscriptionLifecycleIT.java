package com.cloudnova.airport.passenger.service;

import com.cloudnova.airport.passenger.domain.DeliveryTaskEntity;
import com.cloudnova.airport.passenger.domain.FlightSubscriptionEntity;
import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.repo.ChannelIdentityRepository;
import com.cloudnova.airport.passenger.repo.DeliveryTaskRepository;
import com.cloudnova.airport.passenger.repo.FlightSubscriptionRepository;
import com.cloudnova.airport.passenger.repo.PassengerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/** Real-PostgreSQL lifecycle tests for subscribe, stop and reactivation. */
@EnabledIfDockerAvailable
@SpringBootTest(properties = {
        "app.internal-token=passenger-test-token",
        "app.jwt-jwk-set-uri=http://localhost:19999/jwks",
        "app.flight-service-base-url=http://localhost:19998",
        "app.delivery.worker-ms=3600000",
        "app.telegram-token-env-var=IT_UNSET_TELEGRAM_BOT_TOKEN",
        "app.telegram.enabled=false"
})
class SubscriptionLifecycleIT {

    private static final String TENANT = "ams-demo";
    private static final String PROVIDER = "mock-alpha";
    private static final String FLIGHT = "KL1234";
    private static final String DATE = "2026-11-16";
    private static final String DIRECTION = "DEPARTURE";
    private static final String PROVIDER_FLIGHT_ID = "AMS-KL1234-20261116";

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine"));

    @MockitoBean FlightClient flightClient;
    @Autowired SubscriptionService subscriptionService;
    @Autowired PassengerRepository passengers;
    @Autowired ChannelIdentityRepository channels;
    @Autowired FlightSubscriptionRepository subscriptions;
    @Autowired DeliveryTaskRepository deliveryTasks;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        deliveryTasks.deleteAll();
        jdbc.update("delete from passengers.subscription_event");
        subscriptions.deleteAll();
        channels.deleteAll();
        passengers.deleteAll();
    }

    @Test
    void subscribeStopSubscribeReactivatesSameRowAndAuditsTransitions() {
        UUID passengerId = passenger(TENANT);
        when(flightClient.subscribe(TENANT, PROVIDER, FLIGHT, DATE, DIRECTION))
                .thenReturn(response("occ-1"));

        SubscriptionService.SubscribeOutcome created = subscribe(passengerId, TENANT);
        UUID subscriptionId = created.subscription().getId();
        assertThat(created.created()).isTrue();
        assertThat(created.subscription().getCancelledAt()).isNull();

        deliveryTasks.save(task(subscriptionId));
        assertThat(subscriptionService.cancel(passengerId, subscriptionId)).isTrue();
        assertThat(deliveryTasks.count()).isZero();

        SubscriptionService.SubscribeOutcome reactivated = subscribe(passengerId, TENANT);

        assertThat(reactivated.created()).isTrue();
        assertThat(reactivated.subscription().getId()).isEqualTo(subscriptionId);
        assertThat(reactivated.subscription().getCancelledAt()).isNull();
        assertThat(reactivated.subscription().getOccurrenceId()).isEqualTo("occ-1");
        assertThat(deliveryTasks.count()).isZero();
        assertThat(activeCount(passengerId)).isEqualTo(1);
        assertThat(eventTypes(subscriptionId))
                .containsExactlyInAnyOrder("CREATED", "CANCELLED", "REACTIVATED");
    }

    @Test
    void legacyOccurrenceKeyedSubscriptionIsRepairedOnReactivation() {
        UUID passengerId = passenger(TENANT);
        String occurrenceId = "occ-legacy";
        FlightSubscriptionEntity legacy = cancelledSubscription(passengerId, TENANT, occurrenceId);
        legacy.setProviderFlightId(occurrenceId);
        subscriptions.saveAndFlush(legacy);
        when(flightClient.subscribe(TENANT, PROVIDER, FLIGHT, DATE, DIRECTION))
                .thenReturn(response(occurrenceId));

        SubscriptionService.SubscribeOutcome outcome = subscribe(passengerId, TENANT);

        assertThat(outcome.subscription().getId()).isEqualTo(legacy.getId());
        assertThat(outcome.subscription().getProviderFlightId()).isEqualTo(PROVIDER_FLIGHT_ID);
        assertThat(outcome.subscription().getCancelledAt()).isNull();
        assertThat(activeCount(passengerId)).isEqualTo(1);
        assertThat(eventTypes(legacy.getId())).containsExactly("REACTIVATED");
    }

    @Test
    void legacyOccurrenceKeyedActiveSubscriptionIsRepairedInPlace() {
        UUID passengerId = passenger(TENANT);
        String occurrenceId = "occ-legacy-active";
        FlightSubscriptionEntity legacy = cancelledSubscription(passengerId, TENANT, occurrenceId);
        legacy.setProviderFlightId(occurrenceId);
        legacy.setCancelledAt(null);
        subscriptions.saveAndFlush(legacy);
        when(flightClient.subscribe(TENANT, PROVIDER, FLIGHT, DATE, DIRECTION))
                .thenReturn(response(occurrenceId));

        SubscriptionService.SubscribeOutcome outcome = subscribe(passengerId, TENANT);

        assertThat(outcome.created()).isFalse();
        assertThat(outcome.subscription().getId()).isEqualTo(legacy.getId());
        assertThat(outcome.subscription().getProviderFlightId()).isEqualTo(PROVIDER_FLIGHT_ID);
        assertThat(activeCount(passengerId)).isEqualTo(1);
        assertThat(eventTypes(legacy.getId())).isEmpty();
    }

    @Test
    void duplicateConfirmationIsIdempotentAndAddsNoHistory() {
        UUID passengerId = passenger(TENANT);
        when(flightClient.subscribe(TENANT, PROVIDER, FLIGHT, DATE, DIRECTION))
                .thenReturn(response("occ-1"));

        SubscriptionService.SubscribeOutcome first = subscribe(passengerId, TENANT);
        SubscriptionService.SubscribeOutcome second = subscribe(passengerId, TENANT);

        assertThat(second.created()).isFalse();
        assertThat(second.subscription().getId()).isEqualTo(first.subscription().getId());
        assertThat(activeCount(passengerId)).isEqualTo(1);
        assertThat(eventTypes(first.subscription().getId())).containsExactly("CREATED");
    }

    @Test
    void concurrentReactivationLeavesOneActiveRowAndOneTransition() throws Exception {
        UUID passengerId = passenger(TENANT);
        FlightSubscriptionEntity cancelled = cancelledSubscription(passengerId, TENANT, "occ-old");
        when(flightClient.subscribe(TENANT, PROVIDER, FLIGHT, DATE, DIRECTION))
                .thenReturn(response("occ-current"));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        Callable<SubscriptionService.SubscribeOutcome> attempt = () -> {
            ready.countDown();
            if (!go.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("concurrent start timed out");
            }
            return subscribe(passengerId, TENANT);
        };

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<SubscriptionService.SubscribeOutcome> first = pool.submit(attempt);
            Future<SubscriptionService.SubscribeOutcome> second = pool.submit(attempt);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            List<SubscriptionService.SubscribeOutcome> outcomes =
                    List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertThat(outcomes).filteredOn(SubscriptionService.SubscribeOutcome::created).hasSize(1);
        }

        assertThat(activeCount(passengerId)).isEqualTo(1);
        assertThat(subscriptions.findById(cancelled.getId()).orElseThrow().getOccurrenceId())
                .isEqualTo("occ-current");
        assertThat(eventTypes(cancelled.getId())).containsExactly("REACTIVATED");
    }

    @Test
    void reactivationDoesNotCrossPassengerOrTenantBoundaries() {
        UUID passengerA = passenger(TENANT);
        UUID passengerB = passenger(TENANT);
        UUID passengerOtherTenant = passenger("other-tenant");
        FlightSubscriptionEntity target = cancelledSubscription(passengerA, TENANT, "occ-a");
        FlightSubscriptionEntity otherPassenger = cancelledSubscription(passengerB, TENANT, "occ-b");
        FlightSubscriptionEntity otherTenant =
                cancelledSubscription(passengerOtherTenant, "other-tenant", "occ-t");
        when(flightClient.subscribe(TENANT, PROVIDER, FLIGHT, DATE, DIRECTION))
                .thenReturn(response("occ-a-current"));

        SubscriptionService.SubscribeOutcome outcome = subscribe(passengerA, TENANT);

        assertThat(outcome.subscription().getId()).isEqualTo(target.getId());
        assertThat(outcome.subscription().getCancelledAt()).isNull();
        assertThat(subscriptions.findById(otherPassenger.getId()).orElseThrow().getCancelledAt())
                .isNotNull();
        assertThat(subscriptions.findById(otherTenant.getId()).orElseThrow().getCancelledAt())
                .isNotNull();
        assertThat(eventTypes(target.getId())).containsExactly("REACTIVATED");
        assertThat(eventTypes(otherPassenger.getId())).isEmpty();
        assertThat(eventTypes(otherTenant.getId())).isEmpty();
    }

    private SubscriptionService.SubscribeOutcome subscribe(UUID passengerId, String tenantId) {
        return subscriptionService.subscribe(
                passengerId, tenantId, PROVIDER, FLIGHT, DATE, DIRECTION);
    }

    private UUID passenger(String tenantId) {
        PassengerEntity passenger = new PassengerEntity();
        UUID id = UUID.randomUUID();
        passenger.setId(id);
        passenger.setTenantId(tenantId);
        passengers.save(passenger);
        return id;
    }

    private FlightSubscriptionEntity cancelledSubscription(
            UUID passengerId, String tenantId, String occurrenceId) {
        FlightSubscriptionEntity subscription = new FlightSubscriptionEntity();
        subscription.setId(UUID.randomUUID());
        subscription.setPassengerId(passengerId);
        subscription.setTenantId(tenantId);
        subscription.setProviderId(PROVIDER);
        subscription.setProviderFlightId(PROVIDER_FLIGHT_ID);
        subscription.setOperatingFlightNo(FLIGHT);
        subscription.setScheduledDate(LocalDate.parse(DATE));
        subscription.setDirection(DIRECTION);
        subscription.setOccurrenceId(occurrenceId);
        subscription.setCancelledAt(Instant.now());
        return subscriptions.saveAndFlush(subscription);
    }

    private DeliveryTaskEntity task(UUID subscriptionId) {
        DeliveryTaskEntity task = new DeliveryTaskEntity();
        task.setId(UUID.randomUUID());
        task.setEventId(UUID.randomUUID());
        task.setSubscriptionId(subscriptionId);
        task.setChannel("TELEGRAM");
        task.setMessage("old pending notification");
        task.setAttempts(0);
        task.setNextAttemptAt(Instant.now());
        return task;
    }

    private FlightClient.SubscribeResponse response(String occurrenceId) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("providerFlightId", PROVIDER_FLIGHT_ID);
        snapshot.put("operatingFlightNumber", FLIGHT);
        return new FlightClient.SubscribeResponse(
                occurrenceId, UUID.randomUUID().toString(), snapshot);
    }

    private int activeCount(UUID passengerId) {
        return jdbc.queryForObject("""
                select count(*) from passengers.flight_subscription
                where passenger_id = ? and cancelled_at is null
                """, Integer.class, passengerId);
    }

    private List<String> eventTypes(UUID subscriptionId) {
        return jdbc.queryForList("""
                select event_type from passengers.subscription_event
                where subscription_id = ?
                """, String.class, subscriptionId);
    }
}
