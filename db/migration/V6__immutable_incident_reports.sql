CREATE OR REPLACE FUNCTION reject_incident_report_mutation()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'incident reports are immutable once created'
        USING ERRCODE = '55000';
END;
$$;

CREATE TRIGGER incident_reports_reject_update
    BEFORE UPDATE ON incident_reports
    FOR EACH ROW
    EXECUTE FUNCTION reject_incident_report_mutation();

CREATE TRIGGER incident_reports_reject_delete
    BEFORE DELETE ON incident_reports
    FOR EACH ROW
    EXECUTE FUNCTION reject_incident_report_mutation();

COMMENT ON TABLE incident_reports IS
    'Versioned immutable incident report snapshots; UPDATE and DELETE are rejected by database triggers.';
