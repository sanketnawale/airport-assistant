-- Passenger-side subscription lifecycle history. Rows are append-only and
-- retain the exact subscription identity at each transition.
CREATE TABLE passengers.subscription_event (
    id                 uuid        PRIMARY KEY,
    subscription_id    uuid        NOT NULL REFERENCES passengers.flight_subscription (id),
    passenger_id       uuid        NOT NULL,
    event_type         text        NOT NULL
        CHECK (event_type IN ('CREATED', 'REACTIVATED', 'CANCELLED')),
    tenant_id          text        NOT NULL,
    provider_id        text        NOT NULL,
    provider_flight_id text        NOT NULL,
    scheduled_date     date        NOT NULL,
    direction          text        NOT NULL,
    occurred_at        timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_subscription_event_subscription
    ON passengers.subscription_event (subscription_id, occurred_at);
