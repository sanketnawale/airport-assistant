package com.cloudnova.airport.passenger.repo;

import com.cloudnova.airport.passenger.domain.FlightSubscriptionEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FlightSubscriptionRepository extends JpaRepository<FlightSubscriptionEntity, UUID> {

    Optional<FlightSubscriptionEntity> findByPassengerIdAndTenantIdAndProviderIdAndScheduledDateAndDirection(
            UUID passengerId, String tenantId, String providerId, LocalDate scheduledDate, String direction);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from FlightSubscriptionEntity s
            where s.passengerId = :passengerId
              and s.tenantId = :tenantId
              and s.providerId = :providerId
              and s.providerFlightId = :providerFlightId
              and s.scheduledDate = :scheduledDate
              and s.direction = :direction
            """)
    Optional<FlightSubscriptionEntity> findExactForUpdate(
            @Param("passengerId") UUID passengerId,
            @Param("tenantId") String tenantId,
            @Param("providerId") String providerId,
            @Param("providerFlightId") String providerFlightId,
            @Param("scheduledDate") LocalDate scheduledDate,
            @Param("direction") String direction);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from FlightSubscriptionEntity s
            where s.passengerId = :passengerId
              and s.tenantId = :tenantId
              and s.providerId = :providerId
              and s.providerFlightId <> :providerFlightId
              and s.occurrenceId = :occurrenceId
              and s.scheduledDate = :scheduledDate
              and s.direction = :direction
            """)
    List<FlightSubscriptionEntity> findLegacyForKeyForUpdate(
            @Param("passengerId") UUID passengerId,
            @Param("tenantId") String tenantId,
            @Param("providerId") String providerId,
            @Param("providerFlightId") String providerFlightId,
            @Param("occurrenceId") String occurrenceId,
            @Param("scheduledDate") LocalDate scheduledDate,
            @Param("direction") String direction);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from FlightSubscriptionEntity s
            where s.id = :id and s.passengerId = :passengerId
            """)
    Optional<FlightSubscriptionEntity> findByIdAndPassengerIdForUpdate(
            @Param("id") UUID id, @Param("passengerId") UUID passengerId);

    List<FlightSubscriptionEntity> findByPassengerId(UUID passengerId);

    List<FlightSubscriptionEntity> findByPassengerIdAndCancelledAtIsNullOrderByScheduledDateAsc(
            UUID passengerId);

    Optional<FlightSubscriptionEntity> findByIdAndPassengerId(UUID id, UUID passengerId);

    List<FlightSubscriptionEntity> findByTenantIdAndProviderIdAndScheduledDateAndCancelledAtIsNull(
            String tenantId, String providerId, LocalDate scheduledDate);

    List<FlightSubscriptionEntity> findByTenantIdAndProviderIdAndScheduledDate(
            String tenantId, String providerId, LocalDate scheduledDate);
}
