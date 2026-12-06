ALTER TABLE metric_buckets
    ADD COLUMN unique_path_count bigint NOT NULL DEFAULT 0,
    ADD COLUMN collector_lag_seconds double precision NOT NULL DEFAULT 0,
    ADD COLUMN missing_rate double precision NOT NULL DEFAULT 0;

CREATE TABLE ai_models (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    name varchar(64) NOT NULL,
    version varchar(128) NOT NULL,
    feature_schema_version varchar(64) NOT NULL,
    status varchar(16) NOT NULL DEFAULT 'shadow',
    first_seen_at timestamptz NOT NULL DEFAULT now(),
    last_seen_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (name, version)
);

CREATE TABLE ai_inferences (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    site_id uuid NOT NULL REFERENCES sites(id),
    model_id uuid NOT NULL REFERENCES ai_models(id),
    bucket_start timestamptz NOT NULL,
    anomaly_score double precision NOT NULL,
    threshold double precision NOT NULL,
    is_anomaly boolean NOT NULL,
    feature_snapshot jsonb NOT NULL,
    feature_snapshot_hash char(64) NOT NULL,
    latency_ms double precision NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (site_id, model_id, bucket_start)
);

CREATE TABLE detection_signals (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    site_id uuid NOT NULL REFERENCES sites(id),
    detector_key varchar(128) NOT NULL,
    detector_version varchar(64) NOT NULL,
    bucket_start timestamptz NOT NULL,
    observed double precision NOT NULL,
    baseline double precision,
    threshold double precision NOT NULL,
    severity varchar(16) NOT NULL,
    reason varchar(512) NOT NULL,
    evidence jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (site_id, detector_key, detector_version, bucket_start)
);

CREATE TABLE incidents (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    site_id uuid NOT NULL REFERENCES sites(id),
    title varchar(256) NOT NULL,
    type varchar(64) NOT NULL,
    severity varchar(16) NOT NULL,
    status varchar(24) NOT NULL DEFAULT 'open',
    opened_at timestamptz NOT NULL,
    last_signal_at timestamptz NOT NULL,
    closed_at timestamptz
);

CREATE INDEX incidents_site_status_time_idx ON incidents (site_id, status, opened_at DESC);

CREATE TABLE incident_signals (
    incident_id uuid NOT NULL REFERENCES incidents(id),
    signal_id uuid NOT NULL REFERENCES detection_signals(id),
    PRIMARY KEY (incident_id, signal_id)
);

