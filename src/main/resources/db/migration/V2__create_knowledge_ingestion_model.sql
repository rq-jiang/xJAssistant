CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE knowledge_base (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    name VARCHAR(120) NOT NULL,
    description TEXT,
    created_by UUID NOT NULL REFERENCES app_user(id),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (tenant_id, name)
);

CREATE INDEX idx_knowledge_base_tenant ON knowledge_base(tenant_id, created_at DESC);

CREATE TABLE knowledge_document (
    id UUID PRIMARY KEY,
    knowledge_base_id UUID NOT NULL REFERENCES knowledge_base(id) ON DELETE CASCADE,
    tenant_id UUID NOT NULL,
    title VARCHAR(300) NOT NULL,
    published_version_id UUID,
    created_by UUID NOT NULL REFERENCES app_user(id),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    archived_at TIMESTAMPTZ
);

CREATE INDEX idx_knowledge_document_base ON knowledge_document(tenant_id, knowledge_base_id, updated_at DESC);

CREATE TABLE knowledge_document_version (
    id UUID PRIMARY KEY,
    document_id UUID NOT NULL REFERENCES knowledge_document(id) ON DELETE CASCADE,
    version_number INTEGER NOT NULL CHECK (version_number > 0),
    original_filename VARCHAR(512) NOT NULL,
    content_type VARCHAR(255) NOT NULL,
    object_key VARCHAR(900) NOT NULL UNIQUE,
    sha256 CHAR(64) NOT NULL,
    size_bytes BIGINT NOT NULL CHECK (size_bytes > 0),
    status VARCHAR(24) NOT NULL CHECK (status IN ('UPLOADED','QUEUED','PROCESSING','READY','PUBLISHED','FAILED','SUPERSEDED')),
    parser_name VARCHAR(120),
    parser_version VARCHAR(80),
    error_message TEXT,
    uploaded_by UUID NOT NULL REFERENCES app_user(id),
    created_at TIMESTAMPTZ NOT NULL,
    processed_at TIMESTAMPTZ,
    UNIQUE (document_id, version_number)
);

ALTER TABLE knowledge_document
    ADD CONSTRAINT fk_knowledge_document_published_version
    FOREIGN KEY (published_version_id) REFERENCES knowledge_document_version(id);

CREATE INDEX idx_knowledge_version_document ON knowledge_document_version(document_id, version_number DESC);
CREATE INDEX idx_knowledge_version_status ON knowledge_document_version(status, created_at);

CREATE TABLE knowledge_ingestion_job (
    id UUID PRIMARY KEY,
    document_version_id UUID NOT NULL REFERENCES knowledge_document_version(id) ON DELETE CASCADE,
    status VARCHAR(20) NOT NULL CHECK (status IN ('QUEUED','PROCESSING','SUCCEEDED','FAILED','CANCELLED')),
    stage VARCHAR(32) NOT NULL CHECK (stage IN ('UPLOAD','PARSE','CHUNK','EMBED','INDEX','COMPLETE')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    last_error TEXT,
    created_at TIMESTAMPTZ NOT NULL,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ
);

CREATE INDEX idx_ingestion_job_status_created ON knowledge_ingestion_job(status, created_at);
CREATE INDEX idx_ingestion_job_version ON knowledge_ingestion_job(document_version_id, created_at DESC);

CREATE TABLE knowledge_chunk (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    knowledge_base_id UUID NOT NULL REFERENCES knowledge_base(id) ON DELETE CASCADE,
    document_version_id UUID NOT NULL REFERENCES knowledge_document_version(id) ON DELETE CASCADE,
    chunk_index INTEGER NOT NULL CHECK (chunk_index >= 0),
    section_path TEXT,
    content TEXT NOT NULL,
    token_count INTEGER,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL,
    UNIQUE (document_version_id, chunk_index)
);

CREATE INDEX idx_knowledge_chunk_scope ON knowledge_chunk(tenant_id, knowledge_base_id, document_version_id, chunk_index);

CREATE TABLE knowledge_chunk_embedding (
    chunk_id UUID NOT NULL REFERENCES knowledge_chunk(id) ON DELETE CASCADE,
    model_key VARCHAR(200) NOT NULL,
    embedding vector NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (chunk_id, model_key)
);

-- The ANN index is added after the embedding model and vector dimension are selected.
