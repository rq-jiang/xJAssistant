ALTER TABLE app_user ADD UNIQUE (tenant_id,id);
ALTER TABLE knowledge_base ADD UNIQUE (tenant_id,id),
    ADD COLUMN visibility text NOT NULL DEFAULT 'PUBLIC' CHECK (visibility IN ('PUBLIC','RESTRICTED'));
ALTER TABLE knowledge_base ALTER COLUMN visibility SET DEFAULT 'RESTRICTED';

CREATE TABLE access_revision (
    tenant_id uuid PRIMARY KEY,
    revision bigint NOT NULL DEFAULT 1 CHECK (revision>0)
);
INSERT INTO access_revision(tenant_id) SELECT tenant_id FROM app_user UNION SELECT tenant_id FROM knowledge_base;

CREATE TABLE access_subject (
    tenant_id uuid NOT NULL,
    id uuid NOT NULL,
    type text NOT NULL CHECK (type IN ('DEPARTMENT','ROLE')),
    name varchar(100) NOT NULL CHECK (btrim(name)<>''),
    enabled boolean NOT NULL DEFAULT true,
    PRIMARY KEY (tenant_id,id),
    UNIQUE (tenant_id,type,name)
);
CREATE TABLE access_member (
    tenant_id uuid NOT NULL,
    subject_id uuid NOT NULL,
    user_id uuid NOT NULL,
    PRIMARY KEY (tenant_id,subject_id,user_id),
    FOREIGN KEY (tenant_id,subject_id) REFERENCES access_subject,
    FOREIGN KEY (tenant_id,user_id) REFERENCES app_user(tenant_id,id)
);
CREATE INDEX access_member_user ON access_member(tenant_id,user_id);
CREATE TABLE library_grant (
    tenant_id uuid NOT NULL,
    library_id uuid NOT NULL,
    subject_id uuid NOT NULL,
    PRIMARY KEY (tenant_id,library_id,subject_id),
    FOREIGN KEY (tenant_id,subject_id) REFERENCES access_subject,
    FOREIGN KEY (tenant_id,library_id) REFERENCES knowledge_base(tenant_id,id)
);
CREATE TABLE access_audit (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    actor_id uuid NOT NULL,
    revision bigint NOT NULL,
    action text NOT NULL,
    object_id uuid NOT NULL,
    before_state jsonb NOT NULL,
    after_state jsonb NOT NULL,
    trace_id text,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,revision),
    FOREIGN KEY (tenant_id,actor_id) REFERENCES app_user(tenant_id,id)
);
CREATE INDEX access_audit_page ON access_audit(tenant_id,created_at DESC,id DESC);

-- A nullable ACL version makes pre-upgrade rows ineligible even for a public scope.
DO $$
DECLARE old_key name;
BEGIN
    SELECT conname INTO STRICT old_key FROM pg_constraint
    WHERE conrelid='rag_answer_cache'::regclass AND contype='u';
    EXECUTE format('ALTER TABLE rag_answer_cache DROP CONSTRAINT %I',old_key);
END $$;
ALTER TABLE rag_answer_cache ADD COLUMN access_revision bigint,
    ADD COLUMN scope_hash char(64),
    ADD CONSTRAINT cache_by_scope UNIQUE
    (tenant_id,knowledge_revision,access_revision,scope_hash,generation_fingerprint,normalized_question);

-- No row = legacy message. Empty array = verified independent of library content.
CREATE TABLE chat_answer_scope (
    message_id uuid PRIMARY KEY REFERENCES chat_message(id) ON DELETE CASCADE,
    tenant_id uuid NOT NULL,
    library_ids uuid[] NOT NULL
);
