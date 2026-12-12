ALTER TABLE knowledge_ingestion_job
    ADD COLUMN lease_until TIMESTAMPTZ;

CREATE INDEX idx_ingestion_job_lease
    ON knowledge_ingestion_job(status, lease_until)
    WHERE status = 'PROCESSING';
