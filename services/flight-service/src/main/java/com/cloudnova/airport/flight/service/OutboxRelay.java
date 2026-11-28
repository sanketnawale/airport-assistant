package com.cloudnova.airport.flight.service;

import com.cloudnova.airport.flight.config.FlightProperties;
import com.cloudnova.airport.flight.repo.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Relays durable outbox events to the passenger-messaging-service internal
 * endpoint. Delivery is at-least-once with idempotency keys (eventId);
 * consumers must deduplicate. When no endpoint is configured, events remain
 * pending in the outbox (no data loss).
 */
@Component
public class OutboxRelay {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxEventRepository outbox;
    private final FlightProperties properties;
    private final TransactionTemplate tx;
    private final RestClient rest;

    public OutboxRelay(OutboxEventRepository outbox,
                       FlightProperties properties,
                       PlatformTransactionManager transactionManager) {
        this.outbox = outbox;
        this.properties = properties;
        this.tx = new TransactionTemplate(transactionManager);
        this.rest = RestClient.builder().build();
    }

    @Scheduled(fixedDelayString = "${app.relay.interval-ms:10000}")
    public void relay() {
        String endpoint = properties.getRelay().getEndpoint();
        if (endpoint == null || endpoint.isBlank()) {
            return; // relaying disabled; events stay pending
        }
        try {
            List<UUID> ids = tx.execute(status -> outbox.lockPendingIds(Instant.now(), 20));
            if (ids == null || ids.isEmpty()) {
                return;
            }
            tx.executeWithoutResult(status -> {
                for (UUID id : ids) {
                    deliverOne(id, endpoint);
                }
            });
        } catch (Exception e) {
            LOG.warn("Outbox relay pass failed: {}", e.toString());
        }
    }

    private void deliverOne(UUID id, String endpoint) {
        var event = outbox.findById(id).orElse(null);
        if (event == null || event.getDeliveredAt() != null) {
            return;
        }
        try {
            rest.post()
                    .uri(endpoint)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Internal-Token", properties.getInternalToken())
                    .header("Idempotency-Key", event.getId().toString())
                    .body(Map.of(
                            "eventId", event.getId().toString(),
                            "eventType", event.getEventType(),
                            "tenantId", event.getTenantId(),
                            "payload", event.getPayload()))
                    .retrieve()
                    .toBodilessEntity();
            outbox.markDelivered(List.of(event.getId()), Instant.now());
        } catch (Exception e) {
            outbox.markFailed(List.of(event.getId()), nextRetry(event.getDeliveryAttempts()),
                    truncate(e.toString()));
            LOG.debug("Outbox delivery attempt failed for {}: {}", event.getId(), e.toString());
        }
    }

    private Instant nextRetry(int attempts) {
        long seconds = Math.min(60L * (1L << Math.min(attempts, 5)), 3_600);
        return Instant.now().plusSeconds(seconds);
    }

    private String truncate(String message) {
        return message.length() > 200 ? message.substring(0, 200) : message;
    }
}
