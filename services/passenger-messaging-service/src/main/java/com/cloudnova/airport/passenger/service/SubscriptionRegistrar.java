package com.cloudnova.airport.passenger.service;

import com.cloudnova.airport.passenger.domain.FlightSubscriptionEntity;
import com.cloudnova.airport.passenger.domain.SubscriptionEventEntity;
import com.cloudnova.airport.passenger.repo.FlightSubscriptionRepository;
import com.cloudnova.airport.passenger.repo.SubscriptionEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Atomically creates, reactivates or confirms one exact subscription. */
@Service
public class SubscriptionRegistrar {

    private static final Logger LOG = LoggerFactory.getLogger(SubscriptionRegistrar.class);

    private final FlightSubscriptionRepository subscriptions;
    private final SubscriptionEventRepository events;

    public SubscriptionRegistrar(FlightSubscriptionRepository subscriptions,
                                 SubscriptionEventRepository events) {
        this.subscriptions = subscriptions;
        this.events = events;
    }

    @Transactional
    public SubscriptionService.SubscribeOutcome activate(
            UUID passengerId, String tenantId, String providerId, String operatingFlightNumber,
            String providerFlightId, LocalDate scheduledDate, String direction,
            FlightClient.SubscribeResponse response) {
        Optional<FlightSubscriptionEntity> existing = subscriptions.findExactForUpdate(
                passengerId, tenantId, providerId, providerFlightId, scheduledDate, direction);
        if (existing.isPresent()) {
            FlightSubscriptionEntity subscription = existing.get();
            if (subscription.getCancelledAt() == null) {
                return new SubscriptionService.SubscribeOutcome(subscription, response, false);
            }
            subscription.setCancelledAt(null);
            subscription.setOccurrenceId(response.occurrenceId());
            subscriptions.save(subscription);
            events.save(SubscriptionEventEntity.of(
                    subscription, SubscriptionEventEntity.EventType.REACTIVATED));
            return new SubscriptionService.SubscribeOutcome(subscription, response, true);
        }

        List<FlightSubscriptionEntity> legacy = subscriptions.findLegacyForKeyForUpdate(
                passengerId, tenantId, providerId, providerFlightId,
                response.occurrenceId(), scheduledDate, direction);
        if (!legacy.isEmpty()) {
            FlightSubscriptionEntity subscription = legacy.get(0);
            subscription.setProviderFlightId(providerFlightId);
            subscription.setOccurrenceId(response.occurrenceId());
            if (subscription.getCancelledAt() == null) {
                subscriptions.save(subscription);
                LOG.info("Repaired legacy provider flight id for subscription {}",
                        subscription.getId());
                return new SubscriptionService.SubscribeOutcome(subscription, response, false);
            }
            subscription.setCancelledAt(null);
            subscriptions.save(subscription);
            events.save(SubscriptionEventEntity.of(
                    subscription, SubscriptionEventEntity.EventType.REACTIVATED));
            LOG.info("Repaired and reactivated legacy subscription {}", subscription.getId());
            return new SubscriptionService.SubscribeOutcome(subscription, response, true);
        }

        FlightSubscriptionEntity subscription = new FlightSubscriptionEntity();
        subscription.setId(UUID.randomUUID());
        subscription.setPassengerId(passengerId);
        subscription.setTenantId(tenantId);
        subscription.setProviderId(providerId);
        subscription.setProviderFlightId(providerFlightId);
        subscription.setOperatingFlightNo(operatingFlightNumber);
        subscription.setScheduledDate(scheduledDate);
        subscription.setDirection(direction);
        subscription.setOccurrenceId(response.occurrenceId());
        subscriptions.save(subscription);
        events.save(SubscriptionEventEntity.of(
                subscription, SubscriptionEventEntity.EventType.CREATED));
        return new SubscriptionService.SubscribeOutcome(subscription, response, true);
    }
}
