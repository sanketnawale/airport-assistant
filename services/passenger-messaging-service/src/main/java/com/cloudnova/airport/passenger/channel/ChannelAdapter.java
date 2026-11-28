package com.cloudnova.airport.passenger.channel;

import com.cloudnova.airport.passenger.domain.ChannelIdentityEntity;

/**
 * Channel boundary. Telegram and WhatsApp are adapters behind this
 * interface; the business layer never talks to a platform directly.
 * Delivery is at-least-once end to end; adapters must tolerate duplicates.
 */
public interface ChannelAdapter {

    com.cloudnova.airport.passenger.domain.ChannelIdentityEntity.Channel channel();

    /** False until the channel's credentials are configured (secrets only). */
    boolean isConfigured();

    /** Sends one message; may be called more than once for the same task. */
    void send(ChannelIdentityEntity identity, String message);
}
