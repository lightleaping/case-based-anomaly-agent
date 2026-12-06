CREATE TABLE ai_incident_analyses (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    incident_id uuid NOT NULL REFERENCES incidents(id),
    model_name varchar(128) NOT NULL,
    prompt_version varchar(64) NOT NULL,
    evidence_ids jsonb NOT NULL,
    output jsonb,
    validation_status varchar(32) NOT NULL,
    validation_errors jsonb NOT NULL DEFAULT '[]'::jsonb,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ai_incident_analyses_incident_time_idx
    ON ai_incident_analyses (incident_id, created_at DESC);

CREATE TABLE incident_reports (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    incident_id uuid NOT NULL REFERENCES incidents(id),
    version integer NOT NULL CHECK (version > 0),
    snapshot jsonb NOT NULL,
    generated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (incident_id, version)
);

