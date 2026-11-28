-- Telegram journey state, update deduplication and passenger-side unsubscribe.
-- Shared tracking in flight-service is intentionally untouched: a passenger
-- stopping notifications never stops polling for other subscribers.

ALTER TABLE passengers.flight_subscription
    ADD COLUMN cancelled_at timestamptz;

CREATE INDEX idx_subscription_active
    ON passengers.flight_subscription (passenger_id, scheduled_date)
    WHERE cancelled_at IS NULL;

-- One row per bot (non-secret key, e.g. a configured bot key). The lease makes
-- exactly one long-polling consumer active at a time; offsets are persisted so
-- a restart resumes at the last processed update.
CREATE TABLE passengers.telegram_poll_state (
    bot_key        text PRIMARY KEY,
    next_update_id bigint      NOT NULL DEFAULT 0,
    lease_owner    text,
    lease_until    timestamptz,
    updated_at     timestamptz NOT NULL DEFAULT now()
);

-- Incoming update ids are unique and processed at most once. A failure is
-- recorded with a short outcome, never with message contents or tokens.
CREATE TABLE passengers.telegram_update (
    update_id    bigint PRIMARY KEY,
    chat_id      text,
    received_at  timestamptz NOT NULL DEFAULT now(),
    processed_at timestamptz,
    outcome      text
);

-- Conversation state per chat. Tenant/provider are copied from trusted bot
-- configuration at creation time and never from passenger input.
CREATE TABLE passengers.telegram_conversation (
    chat_id                  text PRIMARY KEY,
    passenger_id             uuid REFERENCES passengers.passenger (id),
    tenant_id                text        NOT NULL,
    language                 varchar(8)  NOT NULL DEFAULT 'en',
    state                    text        NOT NULL DEFAULT 'AWAIT_START',
    pending_flight_no        text,
    pending_date             date,
    pending_provider         text,
    pending_direction        text,
    pending_provider_flight_id text,
    pending_occurrence_id    text,
    updated_at               timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_telegram_conversation_passenger
    ON passengers.telegram_conversation (passenger_id);
