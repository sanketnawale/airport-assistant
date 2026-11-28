-- Staff admin service schema. Owned by the staff service DB role only.
-- The schema itself is created by Flyway (spring.flyway.create-schemas).

CREATE TABLE staff.airport (
    id         uuid PRIMARY KEY,
    tenant_id  text        NOT NULL UNIQUE,
    iata       varchar(3)  NOT NULL UNIQUE,
    icao       varchar(4),
    name       text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE staff.staff_user (
    id           uuid PRIMARY KEY,
    subject      text        NOT NULL UNIQUE,
    display_name text,
    created_at   timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE staff.staff_membership (
    id        uuid PRIMARY KEY,
    user_id   uuid        NOT NULL REFERENCES staff.staff_user (id),
    tenant_id text        NOT NULL,
    role      text        NOT NULL
        CHECK (role IN ('VIEWER', 'OPERATIONS', 'MARKETING', 'AIRPORT_ADMIN')),
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT uq_staff_membership UNIQUE (user_id, tenant_id)
);

CREATE INDEX idx_membership_tenant ON staff.staff_membership (tenant_id, role);

CREATE TABLE staff.audit_record (
    id            uuid PRIMARY KEY,
    tenant_id     text        NOT NULL,
    actor_subject text        NOT NULL,
    action        text        NOT NULL,
    detail        jsonb       NOT NULL DEFAULT '{}'::jsonb,
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_audit_tenant_time ON staff.audit_record (tenant_id, created_at DESC);
