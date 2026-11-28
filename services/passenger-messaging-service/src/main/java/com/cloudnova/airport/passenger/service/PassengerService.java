package com.cloudnova.airport.passenger.service;

import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.repo.PassengerRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class PassengerService {

    private final PassengerRepository passengers;

    public PassengerService(PassengerRepository passengers) {
        this.passengers = passengers;
    }

    public PassengerEntity create(String tenantId, String displayName, String language) {
        PassengerEntity e = new PassengerEntity();
        e.setId(UUID.randomUUID());
        e.setTenantId(tenantId);
        e.setDisplayName(displayName);
        e.setLanguage(language);
        return passengers.save(e);
    }

    public Optional<PassengerEntity> get(UUID id) {
        return passengers.findById(id);
    }

    public List<PassengerEntity> list(String tenantId) {
        return passengers.findByTenantId(tenantId);
    }
}
