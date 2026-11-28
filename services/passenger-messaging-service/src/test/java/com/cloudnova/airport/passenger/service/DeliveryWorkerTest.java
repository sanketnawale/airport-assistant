package com.cloudnova.airport.passenger.service;

import com.cloudnova.airport.passenger.channel.ChannelAdapter;
import com.cloudnova.airport.passenger.channel.ChannelDeliveryException;
import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.ChannelIdentityEntity;
import com.cloudnova.airport.passenger.domain.DeliveryTaskEntity;
import com.cloudnova.airport.passenger.domain.FlightSubscriptionEntity;
import com.cloudnova.airport.passenger.repo.ChannelIdentityRepository;
import com.cloudnova.airport.passenger.repo.DeliveryTaskRepository;
import com.cloudnova.airport.passenger.repo.FlightSubscriptionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Typed Telegram failure handling without any network or database. */
class DeliveryWorkerTest {

    @Test
    void blockedUserIsMarkedUnverifiedAndTaskClosed() {
        Fixture f = new Fixture(new ChannelDeliveryException(
                ChannelDeliveryException.Kind.BLOCKED, null, "blocked"));

        f.worker.processBatch(10);

        assertTrue(f.identity.isVerified() == false);
        verify(f.identities).save(f.identity);
        assertNotNull(f.task.getDeliveredAt());
        assertTrue(f.task.getLastError().contains("blocked"));
    }

    @Test
    void rateLimitUsesRetryAfter() {
        Fixture f = new Fixture(new ChannelDeliveryException(
                ChannelDeliveryException.Kind.RATE_LIMITED, Duration.ofSeconds(30), "slow down"));

        Instant before = Instant.now();
        f.worker.processBatch(10);

        assertNull(f.task.getDeliveredAt());
        assertTrue(f.task.getNextAttemptAt().isAfter(before.plusSeconds(25)));
        assertTrue(f.task.getAttempts() == 1);
        assertTrue(f.identity.isVerified());
    }

    private static final class Fixture {
        final DeliveryTaskEntity task = new DeliveryTaskEntity();
        final FlightSubscriptionEntity subscription = new FlightSubscriptionEntity();
        final ChannelIdentityEntity identity = new ChannelIdentityEntity();
        final DeliveryTaskRepository tasks = mock(DeliveryTaskRepository.class);
        final ChannelIdentityRepository identities = mock(ChannelIdentityRepository.class);
        final FlightSubscriptionRepository subscriptions = mock(FlightSubscriptionRepository.class);
        final DeliveryWorker worker;

        Fixture(RuntimeException failure) {
            UUID taskId = UUID.randomUUID();
            UUID subscriptionId = UUID.randomUUID();
            UUID passengerId = UUID.randomUUID();

            task.setId(taskId);
            task.setSubscriptionId(subscriptionId);
            task.setChannel("TELEGRAM");
            task.setMessage("message");
            task.setAttempts(0);
            task.setNextAttemptAt(Instant.now().minusSeconds(1));

            subscription.setId(subscriptionId);
            subscription.setPassengerId(passengerId);

            identity.setId(UUID.randomUUID());
            identity.setPassengerId(passengerId);
            identity.setChannel(ChannelIdentityEntity.Channel.TELEGRAM);
            identity.setExternalRef("42");
            identity.setVerified(true);

            ChannelAdapter adapter = new ChannelAdapter() {
                @Override
                public ChannelIdentityEntity.Channel channel() {
                    return ChannelIdentityEntity.Channel.TELEGRAM;
                }

                @Override
                public boolean isConfigured() {
                    return true;
                }

                @Override
                public void send(ChannelIdentityEntity identity, String message) {
                    throw failure;
                }
            };

            when(tasks.lockPendingIds(any(), anyInt())).thenReturn(List.of(taskId));
            when(tasks.findById(taskId)).thenReturn(Optional.of(task));
            when(subscriptions.findById(subscriptionId)).thenReturn(Optional.of(subscription));
            when(identities.findByPassengerId(passengerId)).thenReturn(List.of(identity));

            worker = new DeliveryWorker(tasks, identities, subscriptions,
                    new NoopTransactions(), List.of(adapter), new AppProperties());
        }
    }

    private static final class NoopTransactions implements PlatformTransactionManager {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    }
}
