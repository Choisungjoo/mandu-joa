-- ADR 0009: login and sessions; ADR 0012 §1: what each user has already seen on the Overview.

-- A BCrypt hash from Spring's DelegatingPasswordEncoder ("{bcrypt}$2a$..."); never the password.
-- NULL means the user cannot sign in with a password.
-- credentials_version goes up on every password change: a session signed in with an older
-- version is refused, so a change ends the user's other sessions (and survives a restart).
ALTER TABLE app_users
    ADD COLUMN password_hash       varchar(255),
    ADD COLUMN credentials_version integer NOT NULL DEFAULT 0 CHECK (credentials_version >= 0);

-- Every sign-in attempt, for throttling (5 failures per email or 20 per IP address within
-- 15 minutes lock that email or address for 15 minutes). The retention run deletes rows older
-- than a day. The typed email is stored lower-cased; the password never is.
CREATE TABLE login_attempts (
    id            uuid         PRIMARY KEY DEFAULT gen_random_uuid(),
    email         varchar(320),
    ip_address    varchar(45),
    outcome       varchar(20)  NOT NULL CHECK (outcome IN ('SUCCEEDED', 'FAILED', 'LOCKED')),
    attempted_at  timestamptz  NOT NULL DEFAULT now()
);

CREATE INDEX ix_login_attempts_email ON login_attempts (email, attempted_at DESC);
CREATE INDEX ix_login_attempts_ip ON login_attempts (ip_address, attempted_at DESC);
CREATE INDEX ix_login_attempts_attempted ON login_attempts (attempted_at);

-- When the user last opened the Overview, and the visit before (ADR 0012 §1: "New" means first
-- stored since the previous visit). Written by POST /api/overview/seen from Stage 5 on.
CREATE TABLE user_view_state (
    user_id                    uuid        PRIMARY KEY REFERENCES app_users (id) ON DELETE CASCADE,
    overview_seen_at           timestamptz,
    previous_overview_seen_at  timestamptz,
    updated_at                 timestamptz NOT NULL DEFAULT now()
);
