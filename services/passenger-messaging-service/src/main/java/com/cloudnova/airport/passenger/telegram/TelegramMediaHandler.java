package com.cloudnova.airport.passenger.telegram;

import com.cloudnova.airport.passenger.media.MediaIntakeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class TelegramMediaHandler {

    private static final Logger LOG = LoggerFactory.getLogger(TelegramMediaHandler.class);

    private final TelegramGateway gateway;
    private final TelegramSessionService sessions;
    private final MediaIntakeService intake;

    public TelegramMediaHandler(TelegramGateway gateway,
                                TelegramSessionService sessions,
                                MediaIntakeService intake) {
        this.gateway = gateway;
        this.sessions = sessions;
        this.intake = intake;
    }

    public void cancelPending(String chatId) {
        intake.cancelForChat(chatId);
    }

    public void handle(TelegramSessionService.Session session, TelegramUpdate.Message message,
                       long updateId) {
        String chatId = message.chat().ref();
        String language = session.language();
        MediaIntakeService.Decision decision = intake.validate(message, session.passenger().getId());
        if (!decision.accepted()) {
            sendOutcome(chatId, language, decision.outcome());
            return;
        }
        try {
            sessions.clearPending(session);
            MediaIntakeService.Outcome outcome = intake.enqueue(chatId,
                    session.passenger().getId(), updateId, decision,
                    session.conversation().getVersion());
            if (outcome == MediaIntakeService.Outcome.ACCEPTED) {
                send(chatId, TelegramMessages.t(language, "media_processing"), List.of());
            } else if (outcome != MediaIntakeService.Outcome.DUPLICATE) {
                sendOutcome(chatId, language, outcome);
            }
        } catch (RuntimeException e) {
            LOG.warn("Media enqueue failed ({})", e.getClass().getSimpleName());
            send(chatId, TelegramMessages.t(language, "media_failed"), List.of());
        }
    }

    private void sendOutcome(String chatId, String language,
                             MediaIntakeService.Outcome outcome) {
        String key = switch (outcome) {
            case DISABLED -> "media_disabled";
            case TOO_LARGE -> "media_too_large";
            case TOO_LONG -> "media_too_long";
            case UNSUPPORTED_FORMAT -> "media_unsupported";
            case TOO_MANY_PENDING -> "media_pending";
            case RATE_LIMITED -> "media_rate_limited";
            case QUEUE_FULL -> "media_busy";
            default -> "media_failed";
        };
        send(chatId, TelegramMessages.t(language, key), List.of());
    }

    private void send(String chatId, String text, List<TelegramGateway.Button> buttons) {
        gateway.sendMessage(chatId, text, buttons);
    }
}
