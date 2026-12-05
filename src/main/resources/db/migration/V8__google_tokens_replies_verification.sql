-- ADR 0006 (Ticket 4: Google Business Profile).

-- OAuth tokens, encrypted with AES-256-GCM by the application. Nothing in this table is
-- readable without TOKEN_ENCRYPTION_KEY, which never reaches the database or Git.
-- connected_accounts.credential_ref points here as 'oauth:<id>'; one grant may serve
-- several connected accounts.
CREATE TABLE oauth_credentials (
    id                       uuid          PRIMARY KEY,
    provider_code            varchar(50)   NOT NULL REFERENCES integration_providers (code),
    ciphertext               bytea         NOT NULL,
    -- 12-byte GCM nonce, new for every write.
    nonce                    bytea         NOT NULL CHECK (octet_length(nonce) = 12),
    -- Which key encrypted the row (a fingerprint of the key, never the key), for rotation.
    key_id                   varchar(64)   NOT NULL,
    access_token_expires_at  timestamptz,
    granted_scopes           text,
    created_at               timestamptz   NOT NULL DEFAULT now(),
    updated_at               timestamptz   NOT NULL DEFAULT now(),
    version                  bigint        NOT NULL DEFAULT 0
);

-- A publication either publishes (creates or updates) a reply or deletes it.
ALTER TABLE response_publications
    ADD COLUMN kind varchar(10) NOT NULL DEFAULT 'PUBLISH' CHECK (kind IN ('PUBLISH', 'DELETE'));

-- Google only allows review calls for locations with Voice of Merchant (verified).
-- Providers without this concept (the mock) report true.
ALTER TABLE business_locations
    ADD COLUMN has_voice_of_merchant boolean NOT NULL DEFAULT true,
    ADD COLUMN voice_of_merchant_reason varchar(100);

-- Google's moderation of our own reply (PENDING, APPROVED, REJECTED, ...). Kept outside
-- raw_payload, which retention clears, so the state of our reply stays visible.
ALTER TABLE interactions
    ADD COLUMN moderation_state varchar(40),
    ADD COLUMN policy_violation varchar(100);
