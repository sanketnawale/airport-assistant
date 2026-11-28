-- Flight service schema. Owned by the flight service DB role only.
-- The schema itself is created by Flyway (spring.flyway.create-schemas).

CREATE TABLE flight.flight_occurrence (
    id                    uuid PRIMARY KEY,
    tenant_id             text        NOT NULL,
    provider_id           text        NOT NULL,
    provider_flight_id    text        NOT NULL,
    scheduled_date        date        NOT NULL,
    direction             text        NOT NULL CHECK (direction IN ('ARRIVAL', 'DEPARTURE')),
    operating_flight_no   text        NOT NULL,
    operating_airline_iata text,
    operating_airline_icao text,
    airport_iata          text        NOT NULL,
    airport_icao          text,
    origin_iata           text,
    origin_icao           text,
    destination_iata      text,
    destination_icao      text,
    airport_timezone      text        NOT NULL,
    times_json            jsonb       NOT NULL DEFAULT '{}'::jsonb,
    codeshares_json       jsonb       NOT NULL DEFAULT '[]'::jsonb,
    terminal              text,
    gate                  text,
    check_in_area         text,
    baggage_belt          text,
    status                text        NOT NULL,
    source_status         text,
    source_status_state   text        NOT NULL,
    source_updated_at     timestamptz,
    retrieved_at          timestamptz NOT NULL,
    retrieval_failed_at   timestamptz,
    freshness             text        NOT NULL,
    last_changes          jsonb       NOT NULL DEFAULT '[]'::jsonb,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_flight_occurrence UNIQUE (tenant_id, provider_id, provider_flight_id, scheduled_date, direction)
);

CREATE INDEX idx_occurrence_identity
    ON flight.flight_occurrence (tenant_id, operating_flight_no, scheduled_date, direction);

-- One tracking job per occurrence: many subscribers share one polling schedule.
CREATE TABLE flight.tracking_job (
    id                    uuid PRIMARY KEY,
    tenant_id             text        NOT NULL,
    provider_id           text        NOT NULL,
    occurrence_id         uuid        NOT NULL UNIQUE REFERENCES flight.flight_occurrence (id),
    next_poll_at          timestamptz NOT NULL DEFAULT now(),
    poll_interval_seconds int         NOT NULL,
    lease_owner           text,
    lease_expires_at      timestamptz,
    attempt_count         int         NOT NULL DEFAULT 0,
    last_error            text,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now()
);

-- Candidate selection filters next_poll_at and lease_expires_at with a bound
-- timestamp (:now), so this is a plain composite index. A partial index using
-- now() is not allowed: now() is not IMMUTABLE.
CREATE INDEX idx_tracking_due
    ON flight.tracking_job (next_poll_at, lease_expires_at);

-- Transactional outbox: written in the same transaction as data changes.
CREATE TABLE flight.outbox_event (
    id                uuid PRIMARY KEY,
    tenant_id         text        NOT NULL,
    occurrence_id     uuid        NOT NULL,
    event_type        text        NOT NULL,
    payload           jsonb       NOT NULL,
    created_at        timestamptz NOT NULL DEFAULT now(),
    delivered_at      timestamptz,
    delivery_attempts int         NOT NULL DEFAULT 0,
    next_attempt_at   timestamptz NOT NULL DEFAULT now(),
    last_error        text
);

CREATE INDEX idx_outbox_pending
    ON flight.outbox_event (next_attempt_at)
    WHERE delivered_at IS NULL;
