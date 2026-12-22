-- Synthetic aftercare only. Keep the request ledger independent of chat deletion.
CREATE TABLE aftercare (
 id uuid PRIMARY KEY,
 request_id uuid NOT NULL UNIQUE,
 owner text NOT NULL,
 login text NOT NULL,
 session_id uuid NOT NULL,
 line uuid NOT NULL,
 suffix text NOT NULL,
 product text NOT NULL,
 kind text NOT NULL,
 quantity integer NOT NULL CHECK (quantity > 0),
 reason text NOT NULL,
 revision bigint NOT NULL,
 deadline bigint NOT NULL,
 expires bigint NOT NULL,
 state text NOT NULL CHECK (state IN ('DRAFT','CANCELLED','INVALID','SUBMITTING','UNKNOWN','ACCEPTED','REJECTED','APPROVED','DENIED')),
 version bigint NOT NULL DEFAULT 1,
 receipt text,
 serial bigint NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX aftercare_active ON aftercare(owner,line)
 WHERE state IN ('SUBMITTING','UNKNOWN','ACCEPTED');
CREATE INDEX aftercare_session ON aftercare(owner,session_id);
