CREATE TABLE tenant_knowledge_revision (
    tenant_id UUID PRIMARY KEY,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision > 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO tenant_knowledge_revision(tenant_id)
SELECT tenant_id FROM knowledge_base
UNION
SELECT tenant_id FROM app_user
ON CONFLICT (tenant_id) DO NOTHING;

CREATE TABLE rag_answer_cache (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    knowledge_revision BIGINT NOT NULL,
    normalized_question TEXT NOT NULL,
    question TEXT NOT NULL,
    question_embedding vector(1024) NOT NULL,
    generation_fingerprint CHAR(64) NOT NULL,
    answer TEXT NOT NULL,
    citations_json JSONB NOT NULL,
    hit_count BIGINT NOT NULL DEFAULT 0 CHECK (hit_count >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_hit_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ NOT NULL,
    UNIQUE (tenant_id, knowledge_revision, generation_fingerprint, normalized_question)
);

CREATE INDEX idx_rag_answer_cache_exact
    ON rag_answer_cache(tenant_id, knowledge_revision, generation_fingerprint, normalized_question);
CREATE INDEX idx_rag_answer_cache_expiry
    ON rag_answer_cache(expires_at);
CREATE INDEX idx_rag_answer_cache_embedding
    ON rag_answer_cache USING hnsw (question_embedding vector_cosine_ops);
