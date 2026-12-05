package com.example.helloworld.persistence.credentials

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * SQL on `oauth_credentials` (ADR 0006, section 3). It handles ciphertext only: encryption and
 * decryption happen in the application layer, so nothing here can read a token.
 */
@Repository
class OAuthCredentialRepository(private val jdbc: NamedParameterJdbcTemplate) {

    data class Row(
        val id: UUID,
        val providerCode: String,
        val ciphertext: ByteArray,
        val nonce: ByteArray,
        val keyId: String,
        val accessTokenExpiresAt: Instant?,
        val grantedScopes: String?,
    ) {
        override fun toString() = "Row(id=$id, providerCode=$providerCode, keyId=$keyId, expiresAt=$accessTokenExpiresAt)"
        override fun equals(other: Any?) = other is Row && other.id == id
        override fun hashCode() = id.hashCode()
    }

    fun insert(row: Row) {
        jdbc.update(
            """
            INSERT INTO oauth_credentials (id, provider_code, ciphertext, nonce, key_id, access_token_expires_at, granted_scopes)
            VALUES (:id, :provider, :ciphertext, :nonce, :keyId, :expiresAt, :scopes)
            """.trimIndent(),
            params(row),
        )
    }

    /** Deletes the grant [id] when no `connected_accounts` row refers to it any more. */
    fun deleteIfUnreferenced(id: UUID): Boolean = jdbc.update(
        """
        DELETE FROM oauth_credentials c WHERE c.id = :id
          AND NOT EXISTS (SELECT 1 FROM connected_accounts a WHERE a.credential_ref = 'oauth:' || c.id::text)
        """.trimIndent(),
        MapSqlParameterSource("id", id),
    ) > 0

    /** Overwrites the encrypted payload; every write uses a new nonce. */
    fun update(row: Row): Boolean = jdbc.update(
        """
        UPDATE oauth_credentials SET ciphertext = :ciphertext, nonce = :nonce, key_id = :keyId,
            access_token_expires_at = :expiresAt, granted_scopes = :scopes,
            updated_at = now(), version = version + 1
        WHERE id = :id
        """.trimIndent(),
        params(row),
    ) == 1

    fun find(id: UUID): Row? = select("SELECT * FROM oauth_credentials WHERE id = :id", id)

    /**
     * Reads the row and locks it until the transaction ends. Refreshes are serialised on this
     * lock, because accounts that share one grant hold different sync leases.
     */
    fun lockForUpdate(id: UUID): Row? = select("SELECT * FROM oauth_credentials WHERE id = :id FOR UPDATE", id)

    fun delete(id: UUID): Boolean = jdbc.update("DELETE FROM oauth_credentials WHERE id = :id", MapSqlParameterSource("id", id)) == 1

    private fun select(sql: String, id: UUID): Row? =
        jdbc.query(sql, MapSqlParameterSource("id", id)) { rs, _ -> rs.toRow() }.singleOrNull()

    private fun params(row: Row) = MapSqlParameterSource()
        .addValue("id", row.id)
        .addValue("provider", row.providerCode)
        .addValue("ciphertext", row.ciphertext)
        .addValue("nonce", row.nonce)
        .addValue("keyId", row.keyId)
        .addValue("expiresAt", row.accessTokenExpiresAt?.let(Timestamp::from))
        .addValue("scopes", row.grantedScopes)

    private fun ResultSet.toRow() = Row(
        id = getObject("id", UUID::class.java),
        providerCode = getString("provider_code"),
        ciphertext = getBytes("ciphertext"),
        nonce = getBytes("nonce"),
        keyId = getString("key_id"),
        accessTokenExpiresAt = getTimestamp("access_token_expires_at")?.toInstant(),
        grantedScopes = getString("granted_scopes"),
    )
}
