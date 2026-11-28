-- Quarantine marker for events that cannot be routed to any subscription.
-- Such events are still stored (at-least-once upstream must not lose them and
-- a 4xx would trigger endless retries), but they never count as notification
-- deliveries. Operators can inspect and replay them after fixing the payload.

ALTER TABLE passengers.received_event
    ADD COLUMN quarantined boolean NOT NULL DEFAULT false;

ALTER TABLE passengers.received_event
    ADD COLUMN quarantine_reason text;

CREATE INDEX idx_received_event_quarantined
    ON passengers.received_event (received_at)
    WHERE quarantined;
