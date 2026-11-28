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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Delivery worker. Claims pending tasks with FOR UPDATE SKIP LOCKED in a
 * short transaction; the actual channel call happens outside any database
 * transaction. Delivery is at-least-once.
 *
 * <p>Channel failures are typed: a blocked user is marked unverified and the
 * task is closed, a rate limit is deferred by Retry-After, retryable errors
 * use bounded exponential backoff, and permanent failures are closed. An
 * unconfigured channel still defers without being dropped.</p>
 */
@Component
public class DeliveryWorker {

    private static final Logger LOG = LoggerFactory.getLogger(DeliveryWorker.class);

    private final DeliveryTaskRepository deliveryTasks;
    private final ChannelIdentityRepository channelIdentityRepository;
    private final FlightSubscriptionRepository subscriptions;
    private final TransactionTemplate tx;
    private final Map<ChannelIdentityEntity.Channel, ChannelAdapter> adapters;
    private final AppProperties properties;

    public DeliveryWorker(DeliveryTaskRepository deliveryTasks,
                          ChannelIdentityRepository channelIdentityRepository,
                          FlightSubscriptionRepository subscriptions,
                          PlatformTransactionManager transactionManager,
                          List<ChannelAdapter> adapterList,
                          AppProperties properties) {
        this.deliveryTasks = deliveryTasks;
        this.channelIdentityRepository = channelIdentityRepository;
        this.subscriptions = subscriptions;
        this.tx = new TransactionTemplate(transactionManager);
        this.adapters = adapterList.stream()
                .collect(Collectors.toMap(ChannelAdapter::channel, Function.identity()));
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${app.delivery.worker-ms:5000}")
    public void run() {
        try {
            int processed = processBatch(20);
            if (processed > 0) {
                LOG.debug("Delivery batch processed {} tasks", processed);
            }
        } catch (Exception e) {
            LOG.warn("Delivery batch failed: {}", e.getClass().getSimpleName());
        }
    }

    int processBatch(int limit) {
        List<UUID> locked = tx.execute(status ->
                deliveryTasks.lockPendingIds(Instant.now(), limit));
        if (locked == null || locked.isEmpty()) {
            return 0;
        }
        for (UUID id : locked) {
            deliverOne(id);
        }
        return locked.size();
    }

    private void deliverOne(UUID id) {
        DeliveryTaskEntity task = deliveryTasks.findById(id).orElse(null);
        if (task == null || task.getDeliveredAt() != null) {
            return;
        }
        ChannelIdentityEntity.Channel channel;
        try {
            channel = ChannelIdentityEntity.Channel.valueOf(task.getChannel());
        } catch (IllegalArgumentException e) {
            close(task, "unknown channel");
            return;
        }
        ChannelAdapter adapter = adapters.get(channel);
        if (adapter == null || !adapter.isConfigured()) {
            deferWithoutLimit(task, adapter == null ? "no adapter" : "channel not configured");
            return;
        }
        FlightSubscriptionEntity subscription = subscriptions.findById(task.getSubscriptionId())
                .orElse(null);
        if (subscription == null) {
            close(task, "subscription vanished");
            return;
        }
        if (subscription.getCancelledAt() != null) {
            close(task, "subscription cancelled");
            return;
        }
        UUID passengerId = subscription.getPassengerId();

        List<ChannelIdentityEntity> identities = channelIdentityRepository.findByPassengerId(passengerId)
                .stream()
                .filter(ci -> ci.getChannel() == channel)
                .filter(ChannelIdentityEntity::isVerified)
                .toList();
        if (identities.isEmpty()) {
            deferWithoutLimit(task, "no verified channel identity");
            return;
        }

        boolean sent = false;
        String lastProblem = null;
        for (ChannelIdentityEntity identity : identities) {
            try {
                adapter.send(identity, task.getMessage());
                sent = true;
            } catch (ChannelDeliveryException e) {
                lastProblem = e.kind().name().toLowerCase();
                switch (e.kind()) {
                    case RATE_LIMITED -> {
                        defer(task, "rate limited", e.retryAfter());
                        return;
                    }
                    case RETRYABLE -> {
                        defer(task, "retryable: " + e.getMessage(), Duration.ZERO);
                        return;
                    }
                    case BLOCKED, PERMANENT -> {
                        // The bot can no longer reach this identity. Do not
                        // retry forever; the user must /start again.
                        identity.setVerified(false);
                        channelIdentityRepository.save(identity);
                    }
                }
            } catch (RuntimeException e) {
                defer(task, "adapter error: " + e.getClass().getSimpleName(), Duration.ZERO);
                return;
            }
        }

        if (sent) {
            task.setDeliveredAt(Instant.now());
            task.setLastError(null);
            deliveryTasks.save(task);
        } else if (lastProblem != null) {
            close(task, "no reachable identity (" + lastProblem + ")");
        } else {
            deferWithoutLimit(task, "no verified channel identity");
        }
    }

    private void close(DeliveryTaskEntity task, String reason) {
        task.setDeliveredAt(Instant.now());
        task.setLastError(truncate(reason));
        deliveryTasks.save(task);
    }

    /** Backoff without a max: used while the channel is not configured. */
    private void deferWithoutLimit(DeliveryTaskEntity task, String reason) {
        task.setAttempts(task.getAttempts() + 1);
        task.setNextAttemptAt(Instant.now().plusSeconds(backoffSeconds(task.getAttempts())));
        task.setLastError(truncate(reason));
        deliveryTasks.save(task);
    }

    private void defer(DeliveryTaskEntity task, String reason, Duration retryAfter) {
        int attempts = task.getAttempts() + 1;
        task.setAttempts(attempts);
        Duration delay = retryAfter != null && !retryAfter.isZero() && !retryAfter.isNegative()
                ? retryAfter : Duration.ofSeconds(backoffSeconds(attempts));
        task.setNextAttemptAt(Instant.now().plus(delay));
        task.setLastError(truncate(reason));
        int max = properties.getTelegram().getDeliveryMaxAttempts();
        if (attempts >= max) {
            task.setDeliveredAt(Instant.now());
            task.setLastError(truncate("gave up after " + attempts + " attempts: " + reason));
        }
        deliveryTasks.save(task);
    }

    private long backoffSeconds(int attempts) {
        return Math.min(60L * (1L << Math.min(attempts, 5)), 3_600);
    }

    private String truncate(String message) {
        return message != null && message.length() > 200 ? message.substring(0, 200) : message;
    }
}
