ALTER TABLE knowledge_ingestion_job ADD COLUMN origin_trace_id varchar(32),
    ADD COLUMN parent_job_id uuid;

CREATE TABLE diagnostic_event (
    occurrence_id uuid PRIMARY KEY, tenant_id uuid NOT NULL, occurred_at timestamptz NOT NULL,
    source varchar(32) NOT NULL, stage varchar(32) NOT NULL,
    level varchar(8) NOT NULL CHECK (level IN ('INFO','WARN','ERROR')),
    code varchar(64) NOT NULL, retryable boolean NOT NULL, summary varchar(200) NOT NULL,
    user_id uuid, trace_id varchar(32), session_id uuid, job_id uuid, event_id uuid, attempt int
);
CREATE INDEX diagnostic_page ON diagnostic_event(tenant_id, occurred_at DESC, occurrence_id DESC);
CREATE INDEX diagnostic_trace ON diagnostic_event(tenant_id, trace_id);
CREATE INDEX diagnostic_job ON diagnostic_event(tenant_id, job_id);
CREATE INDEX diagnostic_time ON diagnostic_event(occurred_at);

CREATE TABLE diagnostic_alert (
    id uuid PRIMARY KEY, tenant_id uuid NOT NULL, source varchar(32) NOT NULL, code varchar(64) NOT NULL,
    status varchar(10) NOT NULL CHECK (status IN ('ACTIVE','RESOLVED')),
    window_count bigint NOT NULL, opened_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    resolved_at timestamptz
);
CREATE UNIQUE INDEX diagnostic_active ON diagnostic_alert(tenant_id,source,code) WHERE status='ACTIVE';
CREATE INDEX diagnostic_alert_page ON diagnostic_alert(tenant_id,status,opened_at DESC,id DESC);

CREATE TABLE diagnostic_coverage (
    id uuid PRIMARY KEY, instance_id uuid NOT NULL, started_at timestamptz NOT NULL,
    ended_at timestamptz, state varchar(10) NOT NULL, dropped_count bigint NOT NULL DEFAULT 0
);
