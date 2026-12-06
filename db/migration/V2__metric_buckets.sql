CREATE TABLE metric_buckets (
    site_id uuid NOT NULL REFERENCES sites(id),
    bucket_start timestamptz NOT NULL,
    bucket_seconds integer NOT NULL CHECK (bucket_seconds IN (10, 60)),
    path_group varchar(256) NOT NULL DEFAULT '*',
    request_count bigint NOT NULL,
    error_4xx_count bigint NOT NULL,
    error_5xx_count bigint NOT NULL,
    duration_mean_ms double precision NOT NULL,
    duration_p50_ms double precision NOT NULL,
    duration_p95_ms double precision NOT NULL,
    duration_p99_ms double precision NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (site_id, bucket_start, bucket_seconds, path_group)
);

CREATE INDEX metric_buckets_site_resolution_time_idx
    ON metric_buckets (site_id, bucket_seconds, bucket_start DESC);

CREATE TABLE aggregation_runs (
    id bigserial PRIMARY KEY,
    site_id uuid NOT NULL REFERENCES sites(id),
    bucket_seconds integer NOT NULL,
    started_at timestamptz NOT NULL,
    completed_at timestamptz,
    buckets_written integer NOT NULL DEFAULT 0,
    status varchar(16) NOT NULL,
    error_message varchar(512)
);

