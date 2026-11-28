-- Media jobs for Telegram voice notes and ticket photos. The durable row
-- contains only Telegram file metadata and extraction outcome, never OCR/ASR
-- text, audio, images or passenger names. Temporary media lives on disk only
-- while a job is being processed.
ALTER TABLE passengers.telegram_conversation
    ADD COLUMN version bigint NOT NULL DEFAULT 0;

CREATE TABLE passengers.media_job (
    id                    uuid PRIMARY KEY,
    passenger_id          uuid        NOT NULL REFERENCES passengers.passenger (id),
    chat_id               text        NOT NULL,
    telegram_update_id    bigint      NOT NULL,
    kind                  text        NOT NULL CHECK (kind IN ('VOICE', 'PHOTO')),
    file_id               text        NOT NULL,
    file_unique_id        text,
    status                text        NOT NULL
        CHECK (status IN ('QUEUED', 'PROCESSING', 'COMPLETED', 'FAILED', 'CANCELLED', 'SUPERSEDED')),
    attempts              int         NOT NULL DEFAULT 0,
    next_attempt_at       timestamptz NOT NULL DEFAULT now(),
    lease_owner           text,
    lease_until           timestamptz,
    temp_path             text,
    error_code            text,
    conversation_version  bigint      NOT NULL,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    completed_at          timestamptz,
    CONSTRAINT uq_media_update_kind UNIQUE (telegram_update_id, kind)
);

CREATE INDEX idx_media_job_queue
    ON passengers.media_job (status, next_attempt_at, created_at)
    WHERE status = 'QUEUED';

CREATE INDEX idx_media_job_passenger
    ON passengers.media_job (passenger_id, created_at DESC);

-- One global media-processing lease. Initial deployment runs exactly one
-- OCR/ASR job at a time even if several Java replicas are active.
CREATE TABLE passengers.media_worker_state (
    id          text PRIMARY KEY CHECK (id = 'global'),
    lease_owner text,
    lease_until timestamptz
);
