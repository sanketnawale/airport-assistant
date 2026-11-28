package com.cloudnova.airport.passenger.repo;

import com.cloudnova.airport.passenger.domain.DeliveryTaskEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface DeliveryTaskRepository extends JpaRepository<DeliveryTaskEntity, UUID> {

    @Query(value = """
            select id from passengers.delivery_task
            where delivered_at is null and next_attempt_at <= :now
            order by next_attempt_at
            limit :limit
            for update skip locked
            """, nativeQuery = true)
    List<UUID> lockPendingIds(@Param("now") Instant now, @Param("limit") int limit);

    @Modifying
    @Query("delete from DeliveryTaskEntity t where t.subscriptionId = :subscriptionId and t.deliveredAt is null")
    int deletePendingForSubscription(@Param("subscriptionId") UUID subscriptionId);
}
