package com.cloudnova.airport.passenger.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "telegram_conversation", schema = "passengers")
public class TelegramConversationEntity {

    @Id
    @Column(name = "chat_id")
    private String chatId;

    @Column(name = "passenger_id")
    private UUID passengerId;

    @Column(name = "tenant_id", nullable = false)
    private String tenantId;

    @Column(name = "language", nullable = false)
    private String language = "en";

    @Column(name = "state", nullable = false)
    private String state = "AWAIT_START";

    @Column(name = "pending_flight_no")
    private String pendingFlightNo;

    @Column(name = "pending_date")
    private LocalDate pendingDate;

    @Column(name = "pending_provider")
    private String pendingProvider;

    @Column(name = "pending_direction")
    private String pendingDirection;

    @Column(name = "pending_provider_flight_id")
    private String pendingProviderFlightId;

    @Column(name = "pending_occurrence_id")
    private String pendingOccurrenceId;

    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "pending_origin_iata")
    private String pendingOriginIata;

    @Column(name = "pending_destination_iata")
    private String pendingDestinationIata;

    @Column(name = "pending_time_window")
    private String pendingTimeWindow;

    @Column(name = "pending_place_role")
    private String pendingPlaceRole;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public String getChatId() { return chatId; }
    public void setChatId(String chatId) { this.chatId = chatId; }
    public UUID getPassengerId() { return passengerId; }
    public void setPassengerId(UUID passengerId) { this.passengerId = passengerId; }
    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }
    public String getLanguage() { return language; }
    public void setLanguage(String language) { this.language = language; }
    public String getState() { return state; }
    public void setState(String state) { this.state = state; }
    public String getPendingFlightNo() { return pendingFlightNo; }
    public void setPendingFlightNo(String pendingFlightNo) { this.pendingFlightNo = pendingFlightNo; }
    public LocalDate getPendingDate() { return pendingDate; }
    public void setPendingDate(LocalDate pendingDate) { this.pendingDate = pendingDate; }
    public String getPendingProvider() { return pendingProvider; }
    public void setPendingProvider(String pendingProvider) { this.pendingProvider = pendingProvider; }
    public String getPendingDirection() { return pendingDirection; }
    public void setPendingDirection(String pendingDirection) { this.pendingDirection = pendingDirection; }
    public String getPendingProviderFlightId() { return pendingProviderFlightId; }
    public void setPendingProviderFlightId(String pendingProviderFlightId) { this.pendingProviderFlightId = pendingProviderFlightId; }
    public String getPendingOccurrenceId() { return pendingOccurrenceId; }
    public void setPendingOccurrenceId(String pendingOccurrenceId) { this.pendingOccurrenceId = pendingOccurrenceId; }
    public long getVersion() { return version; }
    public void setVersion(long version) { this.version = version; }
    public String getPendingOriginIata() { return pendingOriginIata; }
    public void setPendingOriginIata(String pendingOriginIata) { this.pendingOriginIata = pendingOriginIata; }
    public String getPendingDestinationIata() { return pendingDestinationIata; }
    public void setPendingDestinationIata(String pendingDestinationIata) { this.pendingDestinationIata = pendingDestinationIata; }
    public String getPendingTimeWindow() { return pendingTimeWindow; }
    public void setPendingTimeWindow(String pendingTimeWindow) { this.pendingTimeWindow = pendingTimeWindow; }
    public String getPendingPlaceRole() { return pendingPlaceRole; }
    public void setPendingPlaceRole(String pendingPlaceRole) { this.pendingPlaceRole = pendingPlaceRole; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
