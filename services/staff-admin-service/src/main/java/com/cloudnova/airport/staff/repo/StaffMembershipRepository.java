package com.cloudnova.airport.staff.repo;

import com.cloudnova.airport.staff.domain.StaffMembershipEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StaffMembershipRepository extends JpaRepository<StaffMembershipEntity, UUID> {
    Optional<StaffMembershipEntity> findByUserIdAndTenantId(UUID userId, String tenantId);
    List<StaffMembershipEntity> findByTenantId(String tenantId);
    List<StaffMembershipEntity> findByUserId(UUID userId);
}