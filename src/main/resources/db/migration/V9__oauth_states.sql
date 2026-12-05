-- ADR 0006 section 4 (amended 2026-12-06): one row per started OAuth connection.
-- The callback consumes the row once; it expires after 10 minutes. The row then stays as the
-- record of the attempt (result and error, shown on the Connections card) until cleanup deletes
-- it a few days later. Only a hash of `state` is stored; the PKCE verifier is cleared on use.
CREATE TABLE oauth_states (
    id               uuid         PRIMARY KEY DEFAULT gen_random_uuid(),
    provider_code    varchar(50)  NOT NULL REFERENCES integration_providers (code),
    organization_id  uuid         NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    -- SHA-256 (hex) of the state sent to the provider.
    state_hash       varchar(64)  NOT NULL,
    -- PKCE verifier; set to NULL as soon as the callback uses the row.
    code_verifier    varchar(128),
    status           varchar(20)  NOT NULL DEFAULT 'PENDING'
                     CHECK (status IN ('PENDING', 'USED', 'CONNECTED', 'FAILED', 'EXPIRED')),
    error_code       varchar(100),
    error_message    text,
    accounts_found   integer,
    created_at       timestamptz  NOT NULL DEFAULT now(),
    expires_at       timestamptz  NOT NULL,
    completed_at     timestamptz,
    CONSTRAINT uq_oauth_states_state_hash UNIQUE (state_hash),
    CONSTRAINT ck_oauth_states_verifier CHECK (status = 'PENDING' OR code_verifier IS NULL)
);

CREATE INDEX ix_oauth_states_created_at ON oauth_states (created_at);
