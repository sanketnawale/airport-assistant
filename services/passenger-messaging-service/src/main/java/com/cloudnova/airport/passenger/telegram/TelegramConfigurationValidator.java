package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.config.AppProperties;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Locale;

/**
 * Fails fast when polling is enabled but the effective Telegram configuration
 * cannot work. Logs only non-secret status fields.
 */
@Component
public class TelegramConfigurationValidator {

    private static final Logger LOG = LoggerFactory.getLogger(TelegramConfigurationValidator.class);

    private final AppProperties properties;
    private final TelegramGateway gateway;

    public TelegramConfigurationValidator(AppProperties properties, TelegramGateway gateway) {
        this.properties = properties;
        this.gateway = gateway;
    }

    @PostConstruct
    void validateOnStartup() {
        validate();
    }

    public void validate() {
        AppProperties.Telegram telegram = properties.getTelegram();
        int pollTimeoutSeconds = telegram.getPollTimeoutSeconds();

        if (!telegram.isEnabled()) {
            LOG.info("Telegram polling disabled: app.telegram.enabled=false, pollTimeoutSeconds={}; "
                    + "no getUpdates consumer will run", pollTimeoutSeconds);
            return;
        }

        if (!gateway.isConfigured()) {
            throw new IllegalStateException(
                    "Telegram polling is enabled but TELEGRAM_BOT_TOKEN is not set");
        }
        if (telegram.getTenantId() == null || telegram.getTenantId().isBlank()
                || telegram.getProviderId() == null || telegram.getProviderId().isBlank()) {
            throw new IllegalStateException(
                    "Telegram polling is enabled but tenant-id/provider-id is not configured");
        }
        if (pollTimeoutSeconds <= 0) {
            throw new IllegalStateException(
                    "Telegram polling is enabled but pollTimeoutSeconds must be greater than zero");
        }
        int requestTimeoutSeconds = TelegramApiClient.requestTimeoutSeconds(pollTimeoutSeconds);
        if (requestTimeoutSeconds <= pollTimeoutSeconds) {
            throw new IllegalStateException(
                    "Telegram polling is enabled but the request timeout does not exceed the long-poll timeout");
        }
        if (telegram.getPollIntervalMs() <= 0) {
            throw new IllegalStateException(
                    "Telegram polling is enabled but pollIntervalMs must be greater than zero");
        }
        if (telegram.getLeaseSeconds() <= pollTimeoutSeconds) {
            throw new IllegalStateException(
                    "Telegram polling is enabled but leaseSeconds must exceed pollTimeoutSeconds");
        }

        URI baseUri = validateBaseUrl(telegram.getApiBaseUrl());

        LOG.info("Telegram polling enabled: botKey={}, tenantId={}, providerId={}, airportIata={}, "
                        + "simulatedLabel={}, pollTimeoutSeconds={}, requestTimeoutSeconds={}, "
                        + "pollIntervalMs={}, leaseSeconds={}, apiBaseHost={}",
                telegram.getBotKey(), telegram.getTenantId(), telegram.getProviderId(),
                telegram.getAirportIata(),
                telegram.getSimulatedLabel() != null && !telegram.getSimulatedLabel().isBlank(),
                pollTimeoutSeconds, requestTimeoutSeconds,
                telegram.getPollIntervalMs(), telegram.getLeaseSeconds(), baseUri.getHost());
    }

    private URI validateBaseUrl(String value) {
        URI uri;
        try {
            uri = URI.create(value == null ? "" : value.trim());
        } catch (RuntimeException e) {
            throw new IllegalStateException("Telegram polling is enabled but the API base URL is invalid");
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || !(scheme.toLowerCase(Locale.ROOT).equals("http")
                || scheme.toLowerCase(Locale.ROOT).equals("https"))
                || uri.getHost() == null
                || uri.getHost().isBlank()
                || uri.getUserInfo() != null) {
            throw new IllegalStateException("Telegram polling is enabled but the API base URL is invalid");
        }
        return uri;
    }
}
