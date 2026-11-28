package com.cloudnova.airport.passenger.channel;

import com.cloudnova.airport.passenger.domain.ChannelIdentityEntity;
import com.cloudnova.airport.passenger.telegram.TelegramException;
import com.cloudnova.airport.passenger.telegram.TelegramGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Sends delivery messages through the Telegram gateway. It knows nothing
 * about flights or subscriptions; the message text is already rendered.
 * Token handling lives entirely in the gateway, so this adapter never builds
 * a URL and never logs a chat reference.
 */
@Component
public class TelegramChannelAdapter implements ChannelAdapter {

    private static final Logger LOG = LoggerFactory.getLogger(TelegramChannelAdapter.class);

    private final TelegramGateway gateway;

    public TelegramChannelAdapter(TelegramGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public ChannelIdentityEntity.Channel channel() {
        return ChannelIdentityEntity.Channel.TELEGRAM;
    }

    @Override
    public boolean isConfigured() {
        return gateway.isConfigured();
    }

    @Override
    public void send(ChannelIdentityEntity identity, String message) {
        if (!gateway.isConfigured()) {
            throw new ChannelDeliveryException(ChannelDeliveryException.Kind.RETRYABLE, null,
                    "Telegram not configured");
        }
        try {
            gateway.sendMessage(identity.getExternalRef(), message, List.of());
        } catch (TelegramException e) {
            ChannelDeliveryException.Kind kind = switch (e.kind()) {
                case BLOCKED -> ChannelDeliveryException.Kind.BLOCKED;
                case RATE_LIMITED -> ChannelDeliveryException.Kind.RATE_LIMITED;
                case PERMANENT -> ChannelDeliveryException.Kind.PERMANENT;
                case RETRYABLE -> ChannelDeliveryException.Kind.RETRYABLE;
            };
            LOG.debug("Telegram delivery failed ({}, HTTP {})", e.kind(), e.status());
            throw new ChannelDeliveryException(kind, e.retryAfter(), e.getMessage());
        }
    }
}
