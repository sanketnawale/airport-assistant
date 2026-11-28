package com.cloudnova.airport.flight.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "flight_occurrence", schema = "flight")
public class FlightOccurrenceEntity {

    public enum Direction { ARRIVAL, DEPARTURE }

    public enum Freshness { CURRENT, STALE, RETRIEVAL_FAILED, UNKNOWN }

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private String tenantId;

    @Column(name = "provider_id", nullable = false)
    private String providerId;

    @Column(name = "provider_flight_id", nullable = false)
    private String providerFlightId;

    @Column(name = "scheduled_date", nullable = false)
    private java.time.LocalDate scheduledDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "direction", nullable = false)
    private Direction direction;

    @Column(name = "operating_flight_no", nullable = false)
    private String operatingFlightNo;

    @Column(name = "operating_airline_iata")
    private String operatingAirlineIata;

    @Column(name = "operating_airline_icao")
    private String operatingAirlineIcao;

    @Column(name = "airport_iata", nullable = false)
    private String airportIata;

    @Column(name = "airport_icao")
    private String airportIcao;

    @Column(name = "origin_iata")
    private String originIata;

    @Column(name = "origin_icao")
    private String originIcao;

    @Column(name = "destination_iata")
    private String destinationIata;

    @Column(name = "destination_icao")
    private String destinationIcao;

    @Column(name = "airport_timezone", nullable = false)
    private String airportTimezone;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "times_json", nullable = false)
    private String timesJson = "{}";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "codeshares_json", nullable = false)
    private String codesharesJson = "[]";

    @Column(name = "terminal")
    private String terminal;

    @Column(name = "gate")
    private String gate;

    @Column(name = "check_in_area")
    private String checkInArea;

    @Column(name = "baggage_belt")
    private String baggageBelt;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "source_status")
    private String sourceStatus;

    @Column(name = "source_status_state", nullable = false)
    private String sourceStatusState;

    @Column(name = "source_updated_at")
    private Instant sourceUpdatedAt;

    @Column(name = "retrieved_at", nullable = false)
    private Instant retrievedAt;

    @Column(name = "retrieval_failed_at")
    private Instant retrievalFailedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "freshness", nullable = false)
    private Freshness freshness;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "last_changes", nullable = false)
    private String lastChanges = "[]";

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false, insertable = false, updatable = false)
    private Instant updatedAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }
    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }
    public String getProviderFlightId() { return providerFlightId; }
    public void setProviderFlightId(String providerFlightId) { this.providerFlightId = providerFlightId; }
    public java.time.LocalDate getScheduledDate() { return scheduledDate; }
    public void setScheduledDate(java.time.LocalDate scheduledDate) { this.scheduledDate = scheduledDate; }
    public Direction getDirection() { return direction; }
    public void setDirection(Direction direction) { this.direction = direction; }
    public String getOperatingFlightNo() { return operatingFlightNo; }
    public void setOperatingFlightNo(String operatingFlightNo) { this.operatingFlightNo = operatingFlightNo; }
    public String getOperatingAirlineIata() { return operatingAirlineIata; }
    public void setOperatingAirlineIata(String operatingAirlineIata) { this.operatingAirlineIata = operatingAirlineIata; }
    public String getOperatingAirlineIcao() { return operatingAirlineIcao; }
    public void setOperatingAirlineIcao(String operatingAirlineIcao) { this.operatingAirlineIcao = operatingAirlineIcao; }
    public String getAirportIata() { return airportIata; }
    public void setAirportIata(String airportIata) { this.airportIata = airportIata; }
    public String getAirportIcao() { return airportIcao; }
    public void setAirportIcao(String airportIcao) { this.airportIcao = airportIcao; }
    public String getOriginIata() { return originIata; }
    public void setOriginIata(String originIata) { this.originIata = originIata; }
    public String getOriginIcao() { return originIcao; }
    public void setOriginIcao(String originIcao) { this.originIcao = originIcao; }
    public String getDestinationIata() { return destinationIata; }
    public void setDestinationIata(String destinationIata) { this.destinationIata = destinationIata; }
    public String getDestinationIcao() { return destinationIcao; }
    public void setDestinationIcao(String destinationIcao) { this.destinationIcao = destinationIcao; }
    public String getAirportTimezone() { return airportTimezone; }
    public void setAirportTimezone(String airportTimezone) { this.airportTimezone = airportTimezone; }
    public String getTimesJson() { return timesJson; }
    public void setTimesJson(String timesJson) { this.timesJson = timesJson; }
    public String getCodesharesJson() { return codesharesJson; }
    public void setCodesharesJson(String codesharesJson) { this.codesharesJson = codesharesJson; }
    public String getTerminal() { return terminal; }
    public void setTerminal(String terminal) { this.terminal = terminal; }
    public String getGate() { return gate; }
    public void setGate(String gate) { this.gate = gate; }
    public String getCheckInArea() { return checkInArea; }
    public void setCheckInArea(String checkInArea) { this.checkInArea = checkInArea; }
    public String getBaggageBelt() { return baggageBelt; }
    public void setBaggageBelt(String baggageBelt) { this.baggageBelt = baggageBelt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getSourceStatus() { return sourceStatus; }
    public void setSourceStatus(String sourceStatus) { this.sourceStatus = sourceStatus; }
    public String getSourceStatusState() { return sourceStatusState; }
    public void setSourceStatusState(String sourceStatusState) { this.sourceStatusState = sourceStatusState; }
    public Instant getSourceUpdatedAt() { return sourceUpdatedAt; }
    public void setSourceUpdatedAt(Instant sourceUpdatedAt) { this.sourceUpdatedAt = sourceUpdatedAt; }
    public Instant getRetrievedAt() { return retrievedAt; }
    public void setRetrievedAt(Instant retrievedAt) { this.retrievedAt = retrievedAt; }
    public Instant getRetrievalFailedAt() { return retrievalFailedAt; }
    public void setRetrievalFailedAt(Instant retrievalFailedAt) { this.retrievalFailedAt = retrievalFailedAt; }
    public Freshness getFreshness() { return freshness; }
    public void setFreshness(Freshness freshness) { this.freshness = freshness; }
    public String getLastChanges() { return lastChanges; }
    public void setLastChanges(String lastChanges) { this.lastChanges = lastChanges; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
