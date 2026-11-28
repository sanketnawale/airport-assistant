package com.cloudnova.airport.staff.repo;

import com.cloudnova.airport.staff.domain.AuditRecordEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AuditRecordRepository extends JpaRepository<AuditRecordEntity, UUID> {
    List<AuditRecordEntity> findByTenantIdOrderByCreatedAtDesc(String tenantId);
}