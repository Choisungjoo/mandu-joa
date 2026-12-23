package com.example.mandujoa.persistence.auth

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * SQL for sign-in (ADR 0009): users with their password hash and membership, login attempts for
 * throttling, and the first owner. Methods do not open transactions; the auth service groups them.
 */
@Repository
class AuthStore(private val jdbc: NamedParameterJdbcTemplate) {

    private fun params(vararg pairs: Pair<String, Any?>) = MapSqlParameterSource().apply {
        pairs.forEach { (k, v) -> addValue(k, if (v is Instant) java.sql.Timestamp.from(v) else v) }
    }

    /** A user with the one organization they belong to (one organization per install). */
    data class UserRow(
        val userId: UUID,
        val email: String,
        val displayName: String?,
        val status: String,
        val passwordHash: String?,
        val credentialsVersion: Int,
        val organizationId: UUID?,
        val organizationName: String?,
        val role: String?,
    )

    private val userSelect = """
        SELECT u.id, u.email, u.display_name, u.status, u.password_hash, u.credentials_version,
               m.organization_id, o.name AS organization_name, m.role
        FROM app_users u
        LEFT JOIN LATERAL (
            SELECT organization_id, role FROM organization_memberships
            WHERE user_id = u.id ORDER BY created_at LIMIT 1
        ) m ON true
        LEFT JOIN organizations o ON o.id = m.organization_id
    """.trimIndent()

    private fun row(rs: java.sql.ResultSet) = UserRow(
        userId = rs.getObject("id", UUID::class.java),
        email = rs.getString("email"),
        displayName = rs.getString("display_name"),
        status = rs.getString("status"),
        passwordHash = rs.getString("password_hash"),
        credentialsVersion = rs.getInt("credentials_version"),
        organizationId = rs.getObject("organization_id", UUID::class.java),
        organizationName = rs.getString("organization_name"),
        role = rs.getString("role"),
    )

    fun userByEmail(email: String): UserRow? =
        jdbc.query("$userSelect WHERE lower(u.email) = lower(:email)", params("email" to email)) { rs, _ -> row(rs) }.firstOrNull()

    fun userById(id: UUID): UserRow? =
        jdbc.query("$userSelect WHERE u.id = :id", params("id" to id)) { rs, _ -> row(rs) }.firstOrNull()

    fun markSignedIn(userId: UUID, at: Instant) {
        jdbc.update(
            "UPDATE app_users SET last_login_at = :at, updated_at = now(), version = version + 1 WHERE id = :id",
            params("id" to userId, "at" to at),
        )
    }

    /** Stores the new hash and bumps the credentials version; returns the new version. */
    fun changePassword(userId: UUID, hash: String): Int = jdbc.queryForObject(
        """
        UPDATE app_users SET password_hash = :hash, credentials_version = credentials_version + 1,
               updated_at = now(), version = version + 1
        WHERE id = :id RETURNING credentials_version
        """.trimIndent(),
        params("id" to userId, "hash" to hash), Int::class.java,
    )!!

    // --- Throttling ---------------------------------------------------------------------------

    /** Stores a sign-in attempt and returns its ID, for [setAttemptOutcome]. */
    fun recordAttempt(email: String?, ipAddress: String?, outcome: String, at: Instant): UUID = jdbc.queryForObject(
        "INSERT INTO login_attempts (email, ip_address, outcome, attempted_at) VALUES (:email, :ip, :outcome, :at) RETURNING id",
        params("email" to email?.lowercase(), "ip" to ipAddress, "outcome" to outcome, "at" to at), UUID::class.java,
    )!!

    fun setAttemptOutcome(id: UUID, outcome: String) {
        jdbc.update("UPDATE login_attempts SET outcome = :outcome WHERE id = :id", params("id" to id, "outcome" to outcome))
    }

    /** Failed attempts for [email] within [window], counted after its last successful sign-in. */
    fun recentEmailFailures(email: String, window: Duration, now: Instant): Int = jdbc.queryForObject(
        """
        SELECT count(*) FROM login_attempts a
        WHERE a.email = :email AND a.outcome = 'FAILED' AND a.attempted_at > :since
          AND a.attempted_at > coalesce((SELECT max(s.attempted_at) FROM login_attempts s
                                         WHERE s.email = :email AND s.outcome = 'SUCCEEDED'), '-infinity')
        """.trimIndent(),
        params("email" to email.lowercase(), "since" to now.minus(window)), Int::class.java,
    )!!

    /** Failed attempts from [ipAddress] within [window]; a success does not reset them. */
    fun recentIpFailures(ipAddress: String, window: Duration, now: Instant): Int = jdbc.queryForObject(
        "SELECT count(*) FROM login_attempts WHERE ip_address = :ip AND outcome = 'FAILED' AND attempted_at > :since",
        params("ip" to ipAddress, "since" to now.minus(window)), Int::class.java,
    )!!

    // --- First owner --------------------------------------------------------------------------

    fun userCount(): Long = jdbc.queryForObject("SELECT count(*) FROM app_users", params(), Long::class.java)!!

    /** The organizations' IDs, at most [limit]. */
    fun organizationIds(limit: Int): List<UUID> =
        jdbc.queryForList("SELECT id FROM organizations ORDER BY created_at LIMIT :limit", params("limit" to limit), UUID::class.java)

    fun slugTaken(slug: String): Boolean =
        jdbc.queryForObject("SELECT count(*) FROM organizations WHERE slug = :slug", params("slug" to slug), Long::class.java)!! > 0

    fun insertOrganization(id: UUID, name: String, slug: String) {
        jdbc.update("INSERT INTO organizations (id, name, slug) VALUES (:id, :name, :slug)",
            params("id" to id, "name" to name, "slug" to slug))
    }

    fun insertUser(id: UUID, email: String, displayName: String?, passwordHash: String) {
        jdbc.update(
            "INSERT INTO app_users (id, email, display_name, password_hash) VALUES (:id, :email, :name, :hash)",
            params("id" to id, "email" to email, "name" to displayName, "hash" to passwordHash),
        )
    }

    fun insertMembership(organizationId: UUID, userId: UUID, role: String) {
        jdbc.update(
            "INSERT INTO organization_memberships (organization_id, user_id, role) VALUES (:org, :user, :role)",
            params("org" to organizationId, "user" to userId, "role" to role),
        )
    }
}
