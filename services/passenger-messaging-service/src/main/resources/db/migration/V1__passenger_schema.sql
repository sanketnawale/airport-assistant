-- Passenger messaging service schema. Owned by the passenger service DB role only.
-- The schema itself is created by Flyway (spring.flyway.create-schemas).

CREATE TABLE passengers.passenger (
    id           uuid PRIMARY KEY,
    tenant_id    text        NOT NULL,
    display_name text,
    language     varchar(8)  NOT NULL DEFAULT 'en',
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_passenger_tenant ON passengers.passenger (tenant_id);

CREATE TABLE passengers.channel_identity (
    id            uuid PRIMARY KEY,
    passenger_id  uuid        NOT NULL REFERENCES passengers.passenger (id),
    channel       text        NOT NULL CHECK (channel IN ('TELEGRAM', 'WHATSAPP')),
    external_ref  text        NOT NULL,
    verified      boolean     NOT NULL DEFAULT false,
    created_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_channel_identity UNIQUE (channel, external_ref)
);

-- Subscriptions are per passenger AND per operating flight occurrence.
-- The unique constraint makes duplicate subscription requests idempotent.
CREATE TABLE passengers.flight_subscription (
    id                    uuid PRIMARY KEY,
    passenger_id          uuid        NOT NULL REFERENCES passengers.passenger (id),
    tenant_id             text        NOT NULL,
    provider_id           text        NOT NULL,
    provider_flight_id    text        NOT NULL,
    operating_flight_no   text        NOT NULL,
    scheduled_date        date        NOT NULL,
    direction             text        NOT NULL,
    occurrence_id         text        NOT NULL,
    created_at            timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_flight_subscription
        UNIQUE (passenger_id, tenant_id, provider_id, provider_flight_id, scheduled_date, direction)
);

CREATE INDEX idx_subscription_occurrence
    ON passengers.flight_subscription (tenant_id, provider_id, provider_flight_id, scheduled_date);

-- Ingested flight events, deduplicated by eventId (at-least-once upstream).
CREATE TABLE passengers.received_event (
    id          uuid PRIMARY KEY,
    tenant_id   text        NOT NULL,
    payload     jsonb       NOT NULL,
    received_at timestamptz NOT NULL DEFAULT now()
);

-- Delivery tasks per subscription per event per channel. The unique key makes
-- redelivery of the same event idempotent; channel is part of the key so a
-- passenger with several channels gets one task per channel.
CREATE TABLE passengers.delivery_task (
    id              uuid PRIMARY KEY,
    event_id        uuid        NOT NULL,
    subscription_id uuid        NOT NULL REFERENCES passengers.flight_subscription (id),
    channel         text        NOT NULL,
    message         text        NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    delivered_at    timestamptz,
    attempts        int         NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    last_error      text,
    CONSTRAINT uq_delivery_task UNIQUE (event_id, subscription_id, channel)
);

CREATE INDEX idx_delivery_pending
    ON passengers.delivery_task (next_attempt_at)
    WHERE delivered_at IS NULL;
