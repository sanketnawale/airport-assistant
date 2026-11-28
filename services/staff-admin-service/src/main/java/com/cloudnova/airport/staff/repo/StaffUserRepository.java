package com.cloudnova.airport.staff.repo;

import com.cloudnova.airport.staff.domain.StaffUserEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface StaffUserRepository extends JpaRepository<StaffUserEntity, UUID> {
    Optional<StaffUserEntity> findBySubject(String subject);
}