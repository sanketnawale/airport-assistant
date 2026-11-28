package com.cloudnova.airport.staff.repo;

import com.cloudnova.airport.staff.domain.AirportEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface AirportRepository extends JpaRepository<AirportEntity, UUID> {
    Optional<AirportEntity> findByTenantId(String tenantId);
}