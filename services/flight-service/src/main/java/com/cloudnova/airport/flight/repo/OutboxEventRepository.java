package com.cloudnova.airport.flight.repo;

import com.cloudnova.airport.flight.domain.OutboxEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, UUID> {

    @Query(value = """
            select id from flight.outbox_event
            where delivered_at is null and next_attempt_at <= :now
            order by created_at
            limit :limit
            for update skip locked
            """, nativeQuery = true)
    List<UUID> lockPendingIds(@Param("now") Instant now, @Param("limit") int limit);

    @Modifying
    @Query(value = """
            update flight.outbox_event
            set delivered_at = :now, last_error = null
            where id in :ids
            """, nativeQuery = true)
    int markDelivered(@Param("ids") List<UUID> ids, @Param("now") Instant now);

    @Modifying
    @Query(value = """
            update flight.outbox_event
            set delivery_attempts = delivery_attempts + 1,
                next_attempt_at = :nextAttemptAt,
                last_error = :error
            where id in :ids
            """, nativeQuery = true)
    int markFailed(@Param("ids") List<UUID> ids, @Param("nextAttemptAt") Instant nextAttemptAt,
                   @Param("error") String error);
}
