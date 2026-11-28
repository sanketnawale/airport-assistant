package com.cloudnova.airport.passenger.telegram;

import java.nio.file.Path;

/** Downloads a Telegram file by id without exposing the bot token URL. */
public interface TelegramMediaDownloader {

    long download(String fileId, Path target, long maxBytes);
}
