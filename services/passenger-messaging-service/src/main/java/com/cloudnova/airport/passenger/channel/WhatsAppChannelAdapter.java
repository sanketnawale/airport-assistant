package com.cloudnova.airport.passenger.channel;

import com.cloudnova.airport.passenger.domain.ChannelIdentityEntity;
import org.springframework.stereotype.Component;

/**
 * WhatsApp adapter placeholder. WhatsApp Business API integration is Phase 2
 * (see docs/backlog.md); the interface boundary already exists so the
 * delivery pipeline needs no changes when the adapter lands.
 */
@Component
public class WhatsAppChannelAdapter implements ChannelAdapter {

    @Override
    public ChannelIdentityEntity.Channel channel() {
        return ChannelIdentityEntity.Channel.WHATSAPP;
    }

    @Override
    public boolean isConfigured() {
        return false; // Phase 2
    }

    @Override
    public void send(ChannelIdentityEntity identity, String message) {
        throw new UnsupportedOperationException(
                "WhatsApp sending is Phase 2; see docs/backlog.md");
    }
}
