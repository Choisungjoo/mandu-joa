-- ADR 0005, Ticket 3.

-- The in-memory mock provider used in dev and tests. Its content is never purged by age
-- (NULL), and is purged on the next retention run after its account is disconnected (0).
-- The app refuses to start in prod with app.provider.mode=mock (ProfileSafetyCheck).
INSERT INTO integration_providers (code, display_name, content_retention_days, disconnected_purge_days)
VALUES ('MOCK', 'Mock provider', NULL, 0);

-- When the provider's connection check last ran for this account. The result itself is
-- stored in connected_accounts.status (ACTIVE, REAUTH_REQUIRED or ERROR).
ALTER TABLE connected_accounts ADD COLUMN last_checked_at timestamptz;
