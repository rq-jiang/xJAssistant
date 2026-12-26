CREATE TABLE rag_obs_cursor (
    tenant_id uuid PRIMARY KEY,
    last_seq bigint NOT NULL CHECK (last_seq > 0)
);

CREATE TABLE rag_observation (
    tenant_id uuid NOT NULL REFERENCES rag_obs_cursor,
    slot smallint NOT NULL CHECK (slot BETWEEN 0 AND 99),
    seq bigint NOT NULL CHECK (seq > 0 AND slot = (seq-1)%100),
    observation_id uuid NOT NULL,
    finished_at timestamptz NOT NULL,
    outcome varchar(12) NOT NULL CHECK (outcome IN ('success','failed','cancelled')),
    path varchar(20) NOT NULL CHECK (path IN ('pending','no_evidence','clarify','insufficient','exact_cache','similar_cache','generation')),
    mode varchar(8) NOT NULL CHECK (mode IN ('vector','hybrid','ranked')),
    cache_error boolean NOT NULL, lexical_timeout boolean NOT NULL,
    revision_changed boolean NOT NULL, rank_timeout boolean NOT NULL,
    vector_n integer CHECK (vector_n >= 0), lexical_n integer CHECK (lexical_n >= 0),
    fused_n integer CHECK (fused_n >= 0), ranked_n integer CHECK (ranked_n >= 0),
    sent_n integer CHECK (sent_n >= 0),
    total_ms bigint NOT NULL CHECK (total_ms >= 0),
    cache_ms bigint CHECK (cache_ms >= 0), embed_ms bigint CHECK (embed_ms >= 0),
    retrieve_ms bigint CHECK (retrieve_ms >= 0), select_ms bigint CHECK (select_ms >= 0),
    generate_ms bigint CHECK (generate_ms >= 0),
    PRIMARY KEY (tenant_id,slot), UNIQUE (tenant_id,seq), UNIQUE (tenant_id,observation_id)
);

CREATE TABLE rag_attempt (
    tenant_id uuid NOT NULL, slot smallint NOT NULL, ordinal smallint NOT NULL,
    role varchar(8) NOT NULL CHECK ((ordinal=1 AND role='primary') OR (ordinal=2 AND role='backup')),
    outcome varchar(12) NOT NULL CHECK (outcome IN ('success','timeout','connect','http_502','http_503','http_504','failed','cancelled')),
    elapsed_ms bigint NOT NULL CHECK (elapsed_ms >= 0),
    first_ms bigint CHECK (first_ms BETWEEN 0 AND elapsed_ms),
    input_tokens integer CHECK (input_tokens >= 0),
    output_tokens integer CHECK (output_tokens >= 0),
    PRIMARY KEY (tenant_id,slot,ordinal),
    FOREIGN KEY (tenant_id,slot) REFERENCES rag_observation ON DELETE CASCADE
);
