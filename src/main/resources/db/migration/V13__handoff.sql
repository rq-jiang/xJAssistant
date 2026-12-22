-- Both workflows serialize on this key, even before a ticket exists.
CREATE TABLE handoff_scope (
    id uuid PRIMARY KEY,
    owner text NOT NULL,
    scope_key text NOT NULL,
    UNIQUE(owner,scope_key)
);
CREATE TABLE handoff_request (
    id uuid PRIMARY KEY,
    scope_id uuid NOT NULL REFERENCES handoff_scope,
    owner text NOT NULL,
    session_id uuid NOT NULL,
    login text,
    revision bigint NOT NULL,
    category text NOT NULL CHECK(category IN ('GENERAL','DEPENDENCY','EVIDENCE','AFTERCARE')),
    template integer NOT NULL DEFAULT 1,
    aftercare_id uuid,
    aft_version bigint,
    shared_ref uuid,
    request_id uuid UNIQUE NOT NULL,
    expires bigint NOT NULL,
    consented_at bigint,
    checked_at bigint,
    terminal_at bigint,
    state text NOT NULL DEFAULT 'DRAFT' CHECK(state IN
      ('DRAFT','CANCELLED','INVALID','SENDING','UNKNOWN','ACCEPTED','TAKEN','RESOLVED','REJECTED')),
    version bigint NOT NULL DEFAULT 1,
    remote_version bigint NOT NULL DEFAULT 0,
    ticket_ref text,
    CHECK((category='AFTERCARE')=(aftercare_id IS NOT NULL)),
    CHECK(shared_ref IS NULL OR aftercare_id IS NOT NULL)
);
CREATE UNIQUE INDEX handoff_active ON handoff_request(scope_id)
    WHERE state IN ('SENDING','UNKNOWN','ACCEPTED','TAKEN');
CREATE INDEX handoff_history ON handoff_request(owner,session_id);
CREATE INDEX handoff_retention ON handoff_request(terminal_at,expires);
CREATE TABLE handoff_event (
    id bigserial PRIMARY KEY,
    handoff_id uuid NOT NULL REFERENCES handoff_request ON DELETE CASCADE,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    action text NOT NULL, old_state text NOT NULL, new_state text NOT NULL,
    elapsed_ms bigint NOT NULL, error_code text NOT NULL
);
