package com.cloudnova.airport.passenger.service;

import com.cloudnova.airport.passenger.config.AppProperties;
import com.cloudnova.airport.passenger.domain.FlightSubscriptionEntity;
import com.cloudnova.airport.passenger.domain.SubscriptionEventEntity;
import com.cloudnova.airport.passenger.repo.DeliveryTaskRepository;
import com.cloudnova.airport.passenger.repo.FlightSubscriptionRepository;
import com.cloudnova.airport.passenger.repo.SubscriptionEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Subscription application logic. Duplicate requests for an active
 * subscription are idempotent; confirming a previously cancelled subscription
 * reactivates the same row and records the transition in the audit history.
 */
@Service
public class SubscriptionService {

    private static final Logger LOG = LoggerFactory.getLogger(SubscriptionService.class);

    private final FlightSubscriptionRepository subscriptions;
    private final DeliveryTaskRepository deliveryTasks;
    private final SubscriptionEventRepository events;
    private final SubscriptionRegistrar registrar;
    private final FlightClient flightClient;
    private final AppProperties properties;

    public SubscriptionService(FlightSubscriptionRepository subscriptions,
                               DeliveryTaskRepository deliveryTasks,
                               SubscriptionEventRepository events,
                               SubscriptionRegistrar registrar,
                               FlightClient flightClient,
                               AppProperties properties) {
        this.subscriptions = subscriptions;
        this.deliveryTasks = deliveryTasks;
        this.events = events;
        this.registrar = registrar;
        this.flightClient = flightClient;
        this.properties = properties;
    }

    public record SubscribeOutcome(FlightSubscriptionEntity subscription,
                                   FlightClient.SubscribeResponse snapshot, boolean created) {
    }

    public SubscribeOutcome subscribe(UUID passengerId, String tenantId, String providerId,
                                      String operatingFlightNumber, String scheduledDate, String direction) {
        FlightClient.SubscribeResponse response;
        try {
            response = flightClient.subscribe(tenantId, providerId, operatingFlightNumber,
                    scheduledDate, direction);
        } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Flight not found for this date");
        }

        LocalDate date = LocalDate.parse(scheduledDate);
        String providerFlightId = providerFlightId(response);
        try {
            return registrar.activate(passengerId, tenantId, providerId, operatingFlightNumber,
                    providerFlightId, date, direction, response);
        } catch (DataIntegrityViolationException race) {
            // A concurrent request inserted this identity first. The failed
            // transaction rolled back; re-read and confirm or reactivate it.
            LOG.debug("Lost subscription insert race; re-reading");
            return registrar.activate(passengerId, tenantId, providerId, operatingFlightNumber,
                    providerFlightId, date, direction, response);
        }
    }

    /** Snapshot contains the flight-service occurrence key; store it for event routing. */
    private String providerFlightId(FlightClient.SubscribeResponse response) {
        Object value = response.snapshot().get("providerFlightId");
        return value != null ? String.valueOf(value) : response.occurrenceId();
    }

    public List<FlightSubscriptionEntity> list(UUID passengerId) {
        return subscriptions.findByPassengerIdAndCancelledAtIsNullOrderByScheduledDateAsc(passengerId);
    }

    public Optional<FlightSubscriptionEntity> find(UUID passengerId, UUID subscriptionId) {
        return subscriptions.findByIdAndPassengerId(subscriptionId, passengerId)
                .filter(s -> s.getCancelledAt() == null);
    }

    /**
     * Passenger-side stop. The subscription becomes inactive and its pending
     * deliveries are removed; delivered history is kept. Shared polling in
     * flight-service continues for other passengers and is not modified.
     */
    @Transactional
    public boolean cancel(UUID passengerId, UUID subscriptionId) {
        Optional<FlightSubscriptionEntity> found =
                subscriptions.findByIdAndPassengerIdForUpdate(subscriptionId, passengerId)
                        .filter(s -> s.getCancelledAt() == null);
        if (found.isEmpty()) {
            return false;
        }
        FlightSubscriptionEntity subscription = found.get();
        subscription.setCancelledAt(java.time.Instant.now());
        subscriptions.save(subscription);
        deliveryTasks.deletePendingForSubscription(subscriptionId);
        events.save(SubscriptionEventEntity.of(
                subscription, SubscriptionEventEntity.EventType.CANCELLED));
        return true;
    }
}
