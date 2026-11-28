package com.cloudnova.airport.passenger.repo;

import com.cloudnova.airport.passenger.domain.PassengerEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PassengerRepository extends JpaRepository<PassengerEntity, UUID> {

    List<PassengerEntity> findByTenantId(String tenantId);
}
