package com.cloudnova.airport.passenger.repo;

import com.cloudnova.airport.passenger.domain.ChannelIdentityEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ChannelIdentityRepository extends JpaRepository<ChannelIdentityEntity, UUID> {

    Optional<ChannelIdentityEntity> findByChannelAndExternalRef(ChannelIdentityEntity.Channel channel, String externalRef);

    List<ChannelIdentityEntity> findByPassengerId(UUID passengerId);
}
