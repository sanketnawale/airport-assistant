package com.cloudnova.airport.passenger.repo;

import com.cloudnova.airport.passenger.domain.SubscriptionEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface SubscriptionEventRepository extends JpaRepository<SubscriptionEventEntity, UUID> {
}
