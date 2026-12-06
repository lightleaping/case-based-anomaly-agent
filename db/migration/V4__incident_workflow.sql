ALTER TABLE incidents ADD COLUMN false_positive boolean NOT NULL DEFAULT false;

CREATE TABLE incident_notes (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    incident_id uuid NOT NULL REFERENCES incidents(id),
    author varchar(120) NOT NULL,
    content varchar(4000) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX incident_notes_incident_time_idx ON incident_notes (incident_id, created_at);

CREATE TABLE incident_status_history (
    id bigserial PRIMARY KEY,
    incident_id uuid NOT NULL REFERENCES incidents(id),
    from_status varchar(24),
    to_status varchar(24) NOT NULL,
    changed_by varchar(120) NOT NULL,
    changed_at timestamptz NOT NULL DEFAULT now()
);

INSERT INTO incident_status_history(incident_id,from_status,to_status,changed_by,changed_at)
SELECT id,NULL,status,'system',opened_at FROM incidents;

