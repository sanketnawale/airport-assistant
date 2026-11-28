package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Long-polling consumer for local development. Exactly one instance consumes
 * a bot at a time thanks to the database lease; offsets and processed update
 * ids are persisted. A restart resumes from the stored offset.
 *
 * <p>No request URL or token is ever logged. A failed send records only a
 * short outcome; failures are not retried indefinitely because the update
 * itself has already been accepted by Telegram.</p>
 */
@Component
public class TelegramPollingWorker {

    private static final Logger LOG = LoggerFactory.getLogger(TelegramPollingWorker.class);
    private static final int BATCH_LIMIT = 50;

    private final TelegramGateway gateway;
    private final TelegramUpdateHandler handler;
    private final TelegramStateStore state;
    private final AppProperties properties;
    private final String owner = "poll-" + UUID.randomUUID();
    private final AtomicBoolean leaseHeldLogged = new AtomicBoolean();

    public TelegramPollingWorker(TelegramGateway gateway,
                                 TelegramUpdateHandler handler,
                                 TelegramStateStore state,
                                 AppProperties properties) {
        this.gateway = gateway;
        this.handler = handler;
        this.state = state;
        this.properties = properties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void logStartup() {
        AppProperties.Telegram telegram = properties.getTelegram();
        if (!telegram.isEnabled()) {
            LOG.info("Telegram polling worker disabled: app.telegram.enabled=false");
            return;
        }
        if (!gateway.isConfigured()) {
            LOG.warn("Telegram polling worker not started: bot token is missing");
            return;
        }
        LOG.info("Telegram polling worker started: pollTimeoutSeconds={}, requestTimeoutSeconds={}, "
                        + "pollIntervalMs={}, leaseSeconds={}",
                telegram.getPollTimeoutSeconds(),
                TelegramApiClient.requestTimeoutSeconds(telegram.getPollTimeoutSeconds()),
                telegram.getPollIntervalMs(), telegram.getLeaseSeconds());
    }

    @Scheduled(fixedDelayString = "${app.telegram.poll-interval-ms:1000}")
    public void poll() {
        if (!properties.getTelegram().isEnabled() || !gateway.isConfigured()) {
            return;
        }
        String botKey = properties.getTelegram().getBotKey();
        try {
            Optional<Long> offset = state.acquireLease(botKey, owner,
                    properties.getTelegram().getLeaseSeconds());
            if (offset.isEmpty()) {
                if (leaseHeldLogged.compareAndSet(false, true)) {
                    LOG.info("Telegram polling worker idle: bot lease is held by another consumer");
                }
                return;
            }
            leaseHeldLogged.set(false);
            List<TelegramUpdate> updates = gateway.getUpdates(offset.get(),
                    properties.getTelegram().getPollTimeoutSeconds(), BATCH_LIMIT);
            for (TelegramUpdate update : updates) {
                process(update, botKey);
            }
        } catch (TelegramException e) {
            LOG.warn("Telegram poll failed ({}, HTTP {})", e.kind(), e.status());
        } catch (RuntimeException e) {
            // Never log the exception message here: transport errors may embed
            // a token-bearing URL.
            LOG.warn("Telegram poll failed ({})", e.getClass().getSimpleName());
        }
    }

    private void process(TelegramUpdate update, String botKey) {
        long updateId = update.updateId();
        if (state.isProcessed(updateId)) {
            state.advance(botKey, updateId + 1);
            return;
        }
        String chatId = update.message() != null ? update.message().chat().ref()
                : update.callback() == null || update.callback().chat() == null ? null
                : update.callback().chat().ref();
        String outcome = "ok";
        try {
            handler.handle(update);
        } catch (TelegramException e) {
            outcome = "telegram-" + e.kind();
            LOG.warn("Telegram update {} failed ({})", updateId, e.kind());
        } catch (RuntimeException e) {
            outcome = "error-" + e.getClass().getSimpleName();
            LOG.warn("Telegram update {} failed ({})", updateId, e.getClass().getSimpleName());
        } finally {
            state.markProcessed(updateId, chatId, outcome);
            state.advance(botKey, updateId + 1);
        }
    }
}
