package com.example.helloworld.persistence.credentials

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * SQL on `oauth_states` (V9, ADR 0006 section 4): the server-side `state` and PKCE verifier of a
 * started OAuth connection, and afterwards the record of how that attempt ended.
 */
@Repository
class OAuthStateRepository(private val jdbc: NamedParameterJdbcTemplate) {

    /** A row the callback just took. [codeVerifier] is only present when [outcome] is [Take.OK]. */
    data class Taken(
        val outcome: Take,
        val id: UUID? = null,
        val organizationId: UUID? = null,
        val providerCode: String? = null,
        val codeVerifier: String? = null,
    ) {
        override fun toString() = "Taken(outcome=$outcome, id=$id)"
    }

    enum class Take { OK, UNKNOWN, ALREADY_USED, EXPIRED }

    /** One attempt, for the Connections card. */
    data class Attempt(
        val id: UUID,
        val providerCode: String,
        val status: String,
        val errorCode: String?,
        val errorMessage: String?,
        val accountsFound: Int?,
        val createdAt: Instant,
        val completedAt: Instant?,
    )

    fun insert(id: UUID, providerCode: String, organizationId: UUID, stateHash: String, codeVerifier: String, expiresAt: Instant) {
        jdbc.update(
            """
            INSERT INTO oauth_states (id, provider_code, organization_id, state_hash, code_verifier, expires_at)
            VALUES (:id, :provider, :org, :hash, :verifier, :expiresAt)
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("id", id).addValue("provider", providerCode).addValue("org", organizationId)
                .addValue("hash", stateHash).addValue("verifier", codeVerifier)
                .addValue("expiresAt", Timestamp.from(expiresAt)),
        )
    }

    /**
     * Takes the row for [stateHash] once: under a row lock, a pending, unexpired row becomes `USED`
     * and its verifier is cleared and returned. An expired row becomes `EXPIRED`. Must run inside
     * a transaction.
     */
    fun take(stateHash: String): Taken = takeLocked(stateHash) ?: Taken(Take.UNKNOWN)

    private fun takeLocked(stateHash: String): Taken? {
        val found = jdbc.query(
            """
            SELECT id, organization_id, provider_code, code_verifier, status, expires_at > now() AS live
            FROM oauth_states WHERE state_hash = :hash FOR UPDATE
            """.trimIndent(),
            MapSqlParameterSource("hash", stateHash),
        ) { rs, _ ->
            Found(
                rs.uuid("id"), rs.uuid("organization_id"), rs.getString("provider_code"),
                rs.getString("code_verifier"), rs.getString("status"), rs.getBoolean("live"),
            )
        }.firstOrNull() ?: return null

        val base = Taken(Take.OK, found.id, found.organizationId, found.providerCode)
        return when {
            found.status != "PENDING" -> base.copy(outcome = if (found.status == "EXPIRED") Take.EXPIRED else Take.ALREADY_USED)
            !found.live -> {
                finish(found.id, "EXPIRED", "state_expired", "The connection was not completed within 10 minutes", null)
                base.copy(outcome = Take.EXPIRED)
            }
            else -> {
                jdbc.update(
                    "UPDATE oauth_states SET status = 'USED', code_verifier = NULL WHERE id = :id",
                    MapSqlParameterSource("id", found.id),
                )
                base.copy(codeVerifier = found.codeVerifier)
            }
        }
    }

    /** Records how the attempt ended. */
    fun finish(id: UUID, status: String, errorCode: String?, errorMessage: String?, accountsFound: Int?) {
        jdbc.update(
            """
            UPDATE oauth_states SET status = :status, code_verifier = NULL, error_code = :code,
                error_message = :message, accounts_found = :found, completed_at = now()
            WHERE id = :id
            """.trimIndent(),
            MapSqlParameterSource()
                .addValue("id", id).addValue("status", status).addValue("code", errorCode?.take(100))
                .addValue("message", errorMessage).addValue("found", accountsFound),
        )
    }

    /**
     * Marks pending rows past their expiry `EXPIRED` (clearing the verifier) and deletes finished
     * rows older than [keep]. Returns the number of rows deleted.
     */
    fun cleanup(keep: Duration): Int {
        jdbc.update(
            """
            UPDATE oauth_states SET status = 'EXPIRED', code_verifier = NULL, error_code = 'state_expired',
                error_message = 'The connection was not completed within 10 minutes', completed_at = now()
            WHERE status = 'PENDING' AND expires_at <= now()
            """.trimIndent(),
            MapSqlParameterSource(),
        )
        return jdbc.update(
            "DELETE FROM oauth_states WHERE status <> 'PENDING' AND created_at < :before",
            MapSqlParameterSource("before", Timestamp.from(Instant.now().minus(keep))),
        )
    }

    fun recent(limit: Int): List<Attempt> = jdbc.query(
        """
        SELECT id, provider_code, status, error_code, error_message, accounts_found, created_at, completed_at
        FROM oauth_states ORDER BY created_at DESC LIMIT :limit
        """.trimIndent(),
        MapSqlParameterSource("limit", limit),
    ) { rs, _ ->
        Attempt(
            rs.uuid("id"), rs.getString("provider_code"), rs.getString("status"), rs.getString("error_code"),
            rs.getString("error_message"), rs.getObject("accounts_found") as Int?,
            rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("completed_at")?.toInstant(),
        )
    }

    private data class Found(
        val id: UUID, val organizationId: UUID, val providerCode: String,
        val codeVerifier: String?, val status: String, val live: Boolean,
    )

    private fun ResultSet.uuid(column: String): UUID = getObject(column, UUID::class.java)
}
