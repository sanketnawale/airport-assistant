package com.cloudnova.airport.passenger.telegram;

/** Minimal incoming update shape; unknown Telegram fields are ignored. */
public record TelegramUpdate(long updateId, Message message, CallbackQuery callback) {

    public record Chat(long id) {
        public String ref() {
            return Long.toString(id);
        }
    }

    public record User(long id, String firstName) {
    }

    public record Voice(String fileId, String fileUniqueId, int durationSeconds,
                        String mimeType, Long fileSize) {
    }

    public record PhotoSize(String fileId, String fileUniqueId, int width, int height,
                            Long fileSize) {
    }

    public record Message(long messageId, Chat chat, String text, String caption,
                          Voice voice, PhotoSize photo) {

        public Message(long messageId, Chat chat, String text) {
            this(messageId, chat, text, null, null, null);
        }

        public boolean hasMedia() {
            return voice != null || photo != null;
        }
    }

    public record CallbackQuery(String id, Chat chat, String data, User from) {
    }
}
