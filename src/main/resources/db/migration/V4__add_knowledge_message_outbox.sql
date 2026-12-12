CREATE TABLE knowledge_outbox_event (
    event_id UUID PRIMARY KEY,
    job_id UUID NOT NULL REFERENCES knowledge_ingestion_job(id) ON DELETE CASCADE,
    event_type VARCHAR(80) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_until TIMESTAMPTZ,
    last_error TEXT,
    UNIQUE (job_id, event_type)
);

CREATE INDEX idx_knowledge_outbox_ready
    ON knowledge_outbox_event(next_attempt_at, created_at)
    WHERE published_at IS NULL;
