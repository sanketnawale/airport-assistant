package com.cloudnova.airport.passenger.telegram;

import java.util.List;

/**
 * Transport-neutral Telegram boundary. The update handler never builds URLs
 * or touches the bot token; the polling worker only calls {@link #getUpdates}.
 */
public interface TelegramGateway {

    boolean isConfigured();

    List<TelegramUpdate> getUpdates(long offset, int timeoutSeconds, int limit);

    void sendMessage(String chatId, String text, List<Button> buttons);

    void answerCallback(String callbackId, String text);

    record Button(String text, String callbackData) {
    }
}
