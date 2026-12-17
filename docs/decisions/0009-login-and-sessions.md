# 0009. Login and sessions

- **Status:** Accepted (2026-12-17)
- **Date:** 2026-12-15
- **Ticket:** 5 — Review Management Dashboard (Stage 1)
- **Plan:** [docs/plans/0009-review-management-dashboard.md](../plans/0009-review-management-dashboard.md)

## Context

Ticket 5's acceptance begins with "a user can log in". The app has no login today:

- Every API is open.
- Audit events name the actor `anonymous (no login)`.
- `PublishPolicy` refuses live publishing "until the login ticket".

The schema already has `organizations`, `app_users` and `organization_memberships` with roles `OWNER`, `ADMIN`, `MANAGER` and `VIEWER` (V1), but no password.

The product ships as a self-hosted open-source release, one install per business, plus a demo site on mock data. Its login faces the internet from the first install, so basic protection cannot wait for the demo work.

## Decision

### 1. Session login with Spring Security

- `spring-boot-starter-security`, with form login answered as JSON:
  - `POST /api/auth/login` takes email and password and returns 200 with the user, or 401.
  - `POST /api/auth/logout`.
  - `GET /api/auth/me` returns the user, organization and role.
- **The session cookie** is `HttpOnly` and `SameSite=Lax`, and `Secure` outside `dev`.
- **Idle timeout:** 8 hours. An absolute limit of 7 days forces a new login.
- **CSRF:** Spring's cookie token (`XSRF-TOKEN`). The app sends it back as `X-XSRF-TOKEN` on every change.
- **No token in the browser:** nothing goes into `localStorage`, and no JWT is used.
- **Every `/api/**` path needs a session**, except:
  - login;
  - the Google OAuth callback, which checks its own `state` (ADR 0006 §4);
  - the dev-only status API, which is removed before release.

### 2. Passwords

- New column `app_users.password_hash` (V11). BCrypt through Spring's `DelegatingPasswordEncoder`, so the algorithm can change later.
- **Password change:** `POST /api/auth/password` takes the current and the new password. The new one needs at least 12 characters. Every other session of that user ends.
- No password appears in code, Git, logs or audit events (CLAUDE.md §4).

### 3. First start: organization and owner

- On startup, if no user exists, the app creates:
  - **the organization**, named by `BOOTSTRAP_ORGANIZATION_NAME`, or reusing the single existing organization if there is exactly one;
  - **its owner**, from `BOOTSTRAP_OWNER_EMAIL` and `BOOTSTRAP_OWNER_PASSWORD`, with role `OWNER`.
- These values come from the environment only (`.env` in `dev`). The app records `auth.bootstrap_owner_created` as a system audit event. It never logs the password.
- If users already exist, the variables are ignored.
- **One organization per install:** a user belongs to one organization. Sign-up and multiple organizations are not built.

### 4. Login throttling

- After 5 failed logins for one email within 15 minutes, that email is locked for 15 minutes.
- After 20 failed logins from one IP address within 15 minutes, that address is locked for 15 minutes.
- The answer stays a plain 401 with "Too many attempts. Try again in a few minutes." It never says whether the email exists.
- Counters are kept in the database (V11 `login_attempts`), so they survive a restart. Rows older than a day are deleted by the daily retention run.

### 5. Who did it: the signed-in user in every audit event

- Audit events:
  - `auth.login_succeeded`;
  - `auth.login_failed`, with the email typed and never the password;
  - `auth.login_locked`, `auth.logout` and `auth.password_changed`.
- Every existing user action (replies, connections, OAuth, manual sync) records the signed-in user with `AuditEvent.byUser` instead of the anonymous actor. A `CurrentUser` accessor gives services the user and organization.

### 6. Roles in Ticket 5's first part

- Every member may use every page and action, with one exception: **a `VIEWER` cannot publish or delete a reply.** The publish service checks it, and the view's `publishBlockedReason` says "Viewers can't publish replies".
- The full permission table per role comes later in Ticket 5 (roadmap piece F).

### 7. Live publishing stays off

- `app.replies.publish-mode=live` keeps refusing.
- Its reason becomes "Live publishing is off: the provider's API access is not approved yet". Login was one of the two conditions; Google's API approval is still open.
- No real Google reply is sent during Ticket 5.

## Architecture tests

Against PostgreSQL (Testcontainers), at the merge of Stage 1 and again at the end of Ticket 5:

1. **Closed by default:** every `/api/**` endpoint, apart from the open paths of §1, answers 401 without a session. A change without the CSRF token answers 403.
2. **Bootstrap:** an empty database plus the variables gives one organization and one owner. A second start creates nothing.
3. **Throttling:** the sixth failed login for one email within 15 minutes is refused even with the right password, and it is audited.
4. **Actor:** a publish made by a signed-in user records that user in `response_drafts.approved_by_user_id` and in the audit event.
5. **Viewer:** a `VIEWER`'s publish request is refused, and nothing is stored.

## Alternatives considered

- **JWT kept in `localStorage`:** rejected. Any script on the page can read it. A session cookie with CSRF is Spring's default and keeps no token in the browser. A future mobile app can get a token endpoint of its own.
- **OAuth login with Google:** postponed. It would tie every install to a Google project. Email and password work in any self-hosted install.
- **Throttling only in the demo mode:** rejected. A self-hosted login is reachable from the internet from day one.
- **A setup page for the first owner:** rejected. Whoever reached a fresh install first would own it. Environment variables keep that in the installer's hands.

## Consequences

- Spring Security joins the stack, and every existing controller test now runs with a signed-in user. That makes Stage 1 heavy.
- V11 adds `app_users.password_hash` and `login_attempts`.
- The audit trail names real people from Stage 1 on.
- This ADR does not switch live publishing on.
