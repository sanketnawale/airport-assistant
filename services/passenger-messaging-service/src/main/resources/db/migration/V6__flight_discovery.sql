-- Flight discovery: route/time-window pending details and opaque
-- passenger-scoped selection tokens with expiry.
ALTER TABLE passengers.telegram_conversation
    ADD COLUMN pending_origin_iata text,
    ADD COLUMN pending_destination_iata text,
    ADD COLUMN pending_time_window text,
    ADD COLUMN pending_place_role text;

CREATE TABLE passengers.telegram_selection (
    token                uuid PRIMARY KEY,
    passenger_id         uuid        NOT NULL REFERENCES passengers.passenger (id),
    chat_id              text        NOT NULL,
    conversation_version bigint      NOT NULL,
    kind                 text        NOT NULL CHECK (kind IN ('OPTION', 'PAGE')),
    payload              jsonb       NOT NULL,
    expires_at           timestamptz NOT NULL,
    created_at           timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_telegram_selection_expires
    ON passengers.telegram_selection (expires_at);
