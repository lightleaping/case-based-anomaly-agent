CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE sites (
    id uuid PRIMARY KEY,
    name varchar(120) NOT NULL,
    timezone varchar(64) NOT NULL DEFAULT 'Asia/Seoul',
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE ingest_keys (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    site_id uuid NOT NULL REFERENCES sites(id),
    key_hash char(64) NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now(),
    revoked_at timestamptz
);

CREATE TABLE collectors (
    id varchar(128) NOT NULL,
    site_id uuid NOT NULL REFERENCES sites(id),
    version varchar(32) NOT NULL,
    last_seen_at timestamptz NOT NULL,
    lag_seconds double precision NOT NULL DEFAULT 0,
    PRIMARY KEY (site_id, id)
);

CREATE TABLE ingest_batches (
    site_id uuid NOT NULL REFERENCES sites(id),
    batch_id uuid NOT NULL,
    collector_id varchar(128) NOT NULL,
    received_at timestamptz NOT NULL DEFAULT now(),
    accepted_count integer NOT NULL,
    duplicate_count integer NOT NULL,
    PRIMARY KEY (site_id, batch_id)
);

CREATE TABLE log_events (
    site_id uuid NOT NULL REFERENCES sites(id),
    event_id uuid NOT NULL,
    occurred_at timestamptz NOT NULL,
    received_at timestamptz NOT NULL DEFAULT now(),
    method varchar(8) NOT NULL,
    path varchar(2048) NOT NULL,
    status smallint NOT NULL CHECK (status BETWEEN 100 AND 599),
    duration_ms double precision NOT NULL CHECK (duration_ms BETWEEN 0 AND 3600000),
    bytes_sent bigint CHECK (bytes_sent >= 0),
    client_ip_hash char(64),
    user_agent varchar(512),
    request_id varchar(128),
    upstream varchar(128),
    PRIMARY KEY (site_id, event_id)
);

CREATE INDEX log_events_site_time_idx ON log_events (site_id, occurred_at DESC);
CREATE INDEX log_events_site_status_time_idx ON log_events (site_id, status, occurred_at DESC);

INSERT INTO sites (id, name) VALUES ('00000000-0000-0000-0000-000000000001', 'LogGuard demo shop');

