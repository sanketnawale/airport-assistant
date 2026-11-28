package com.cloudnova.airport.passenger.repo;

import com.cloudnova.airport.passenger.domain.ReceivedEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface ReceivedEventRepository extends JpaRepository<ReceivedEventEntity, UUID> {
}
