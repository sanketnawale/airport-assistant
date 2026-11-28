package com.cloudnova.airport.passenger.repo;

import com.cloudnova.airport.passenger.domain.MediaJobEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface MediaJobRepository extends JpaRepository<MediaJobEntity, UUID> {

    Optional<MediaJobEntity> findByTelegramUpdateIdAndKind(long telegramUpdateId, MediaJobEntity.Kind kind);

    long countByStatusIn(Collection<MediaJobEntity.Status> statuses);

    long countByPassengerIdAndStatusIn(UUID passengerId, Collection<MediaJobEntity.Status> statuses);

    long countByPassengerIdAndCreatedAtAfter(UUID passengerId, Instant after);

    long deleteByStatusInAndCompletedAtBefore(Collection<MediaJobEntity.Status> statuses, Instant before);
}
