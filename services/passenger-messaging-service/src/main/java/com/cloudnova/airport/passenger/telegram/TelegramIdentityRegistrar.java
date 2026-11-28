package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.domain.ChannelIdentityEntity;
import com.cloudnova.airport.passenger.domain.PassengerEntity;
import com.cloudnova.airport.passenger.repo.ChannelIdentityRepository;
import com.cloudnova.airport.passenger.repo.PassengerRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Component
public class TelegramIdentityRegistrar {

    private final PassengerRepository passengers;
    private final ChannelIdentityRepository identities;

    public TelegramIdentityRegistrar(PassengerRepository passengers,
                                     ChannelIdentityRepository identities) {
        this.passengers = passengers;
        this.identities = identities;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PassengerEntity create(String tenantId, String chatId, String displayName) {
        PassengerEntity passenger = new PassengerEntity();
        passenger.setId(UUID.randomUUID());
        passenger.setTenantId(tenantId);
        passenger.setDisplayName(displayName);
        passenger.setLanguage("en");
        passenger = passengers.save(passenger);

        ChannelIdentityEntity identity = new ChannelIdentityEntity();
        identity.setId(UUID.randomUUID());
        identity.setPassengerId(passenger.getId());
        identity.setChannel(ChannelIdentityEntity.Channel.TELEGRAM);
        identity.setExternalRef(chatId);
        identity.setVerified(true);
        identities.save(identity);
        return passenger;
    }
}
