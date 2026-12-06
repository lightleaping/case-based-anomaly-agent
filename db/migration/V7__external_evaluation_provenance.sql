ALTER TABLE incidents
    ADD COLUMN source_kind varchar(32) NOT NULL DEFAULT 'operational',
    ADD COLUMN source_reference varchar(512),
    ADD COLUMN source_license varchar(64),
    ADD COLUMN injected_fault boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT incidents_source_kind_check CHECK (source_kind IN ('operational', 'external_evaluation'));

COMMENT ON COLUMN incidents.source_reference IS 'Dataset/result provenance only; never used as detector evidence.';
