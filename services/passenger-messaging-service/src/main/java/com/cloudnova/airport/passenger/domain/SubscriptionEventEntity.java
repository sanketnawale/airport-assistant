package com.cloudnova.airport.passenger.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "subscription_event", schema = "passengers")
public class SubscriptionEventEntity {

    public enum EventType {
        CREATED,
        REACTIVATED,
        CANCELLED
    }

    @Id
    private UUID id;

    @Column(name = "subscription_id", nullable = false)
    private UUID subscriptionId;

    @Column(name = "passenger_id", nullable = false)
    private UUID passengerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false)
    private EventType eventType;

    @Column(name = "tenant_id", nullable = false)
    private String tenantId;

    @Column(name = "provider_id", nullable = false)
    private String providerId;

    @Column(name = "provider_flight_id", nullable = false)
    private String providerFlightId;

    @Column(name = "scheduled_date", nullable = false)
    private LocalDate scheduledDate;

    @Column(name = "direction", nullable = false)
    private String direction;

    @Column(name = "occurred_at", nullable = false, insertable = false, updatable = false)
    private Instant occurredAt;

    public static SubscriptionEventEntity of(FlightSubscriptionEntity subscription, EventType type) {
        SubscriptionEventEntity event = new SubscriptionEventEntity();
        event.setId(UUID.randomUUID());
        event.setSubscriptionId(subscription.getId());
        event.setPassengerId(subscription.getPassengerId());
        event.setEventType(type);
        event.setTenantId(subscription.getTenantId());
        event.setProviderId(subscription.getProviderId());
        event.setProviderFlightId(subscription.getProviderFlightId());
        event.setScheduledDate(subscription.getScheduledDate());
        event.setDirection(subscription.getDirection());
        return event;
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getSubscriptionId() { return subscriptionId; }
    public void setSubscriptionId(UUID subscriptionId) { this.subscriptionId = subscriptionId; }
    public UUID getPassengerId() { return passengerId; }
    public void setPassengerId(UUID passengerId) { this.passengerId = passengerId; }
    public EventType getEventType() { return eventType; }
    public void setEventType(EventType eventType) { this.eventType = eventType; }
    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }
    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }
    public String getProviderFlightId() { return providerFlightId; }
    public void setProviderFlightId(String providerFlightId) { this.providerFlightId = providerFlightId; }
    public LocalDate getScheduledDate() { return scheduledDate; }
    public void setScheduledDate(LocalDate scheduledDate) { this.scheduledDate = scheduledDate; }
    public String getDirection() { return direction; }
    public void setDirection(String direction) { this.direction = direction; }
    public Instant getOccurredAt() { return occurredAt; }
}
