package com.cloudnova.airport.flight.repo;

import com.cloudnova.airport.flight.domain.FlightOccurrenceEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FlightOccurrenceRepository extends JpaRepository<FlightOccurrenceEntity, UUID> {

    Optional<FlightOccurrenceEntity> findByTenantIdAndProviderIdAndProviderFlightIdAndScheduledDateAndDirection(
            String tenantId, String providerId, String providerFlightId, LocalDate scheduledDate,
            FlightOccurrenceEntity.Direction direction);

    Optional<FlightOccurrenceEntity> findByTenantIdAndProviderIdAndOperatingFlightNoAndScheduledDateAndDirection(
            String tenantId, String providerId, String operatingFlightNo, LocalDate scheduledDate,
            FlightOccurrenceEntity.Direction direction);

    Optional<FlightOccurrenceEntity> findByTenantIdAndOperatingFlightNoAndScheduledDateAndDirection(
            String tenantId, String operatingFlightNo, LocalDate scheduledDate,
            FlightOccurrenceEntity.Direction direction);

    List<FlightOccurrenceEntity> findByTenantIdAndProviderIdAndScheduledDateAndDirection(
            String tenantId, String providerId, LocalDate scheduledDate,
            FlightOccurrenceEntity.Direction direction);

    List<FlightOccurrenceEntity> findByTenantIdOrderByRetrievedAtDesc(String tenantId, Pageable pageable);
}
