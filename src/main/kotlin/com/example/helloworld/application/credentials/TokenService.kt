package com.example.helloworld.application.credentials

import com.example.helloworld.persistence.credentials.OAuthCredentialRepository
import com.example.helloworld.provider.Credentials
import com.example.helloworld.provider.CredentialStore
import com.example.helloworld.provider.OAuthTokenSource
import com.example.helloworld.provider.ProviderException
import com.example.helloworld.provider.TokenSet
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** `connected_accounts.credential_ref` values: `oauth:<oauth_credentials.id>` (ADR 0006). */
object CredentialRef {
    private const val PREFIX = "oauth:"

    fun of(id: UUID) = "$PREFIX$id"

    /** The row ID, or null when [ref] is not an OAuth reference. */
    fun idOf(ref: String): UUID? =
        ref.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
}

/**
 * The write path for OAuth tokens (ADR 0006, section 3): encrypt and store, refresh, delete.
 * Tokens exist in clear text only in memory, for the length of one call.
 *
 * Refreshes are serialised on the token row (`SELECT … FOR UPDATE`), not on the sync lease:
 * accounts that share one grant hold different leases. After taking the lock the expiry is checked
 * again, so when several runs need a fresh token at once, only one of them calls the provider.
 */
@Service
class TokenService(
    private val repository: OAuthCredentialRepository,
    private val cipher: TokenCipher,
    private val json: ObjectMapper,
    private val tx: TransactionTemplate,
) {
    /** The decrypted payload; never logged. */
    class Tokens(val accessToken: String, val refreshToken: String?, val expiresAt: Instant?) {
        override fun toString() = "Tokens(expiresAt=$expiresAt)"
    }

    /** Stores a new grant and returns its `credential_ref`. */
    fun store(providerCode: String, tokens: TokenSet): String {
        val id = UUID.randomUUID()
        tx.executeWithoutResult {
            repository.insert(seal(id, providerCode, Tokens(tokens.accessToken, tokens.refreshToken, tokens.expiresAt), tokens.scopes))
        }
        return CredentialRef.of(id)
    }

    /** Decrypts the stored tokens. Fails with `AUTH_EXPIRED` when they cannot be read any more. */
    fun read(ref: String): Tokens {
        val row = repository.find(idOf(ref)) ?: throw missing(ref)
        return open(row)
    }

    /**
     * Returns a usable access token, refreshing it first when it expires within [margin]
     * (5 minutes by default, ADR 0006). Run before a sync or a publish.
     */
    fun accessToken(ref: String, source: OAuthTokenSource, margin: Duration = DEFAULT_MARGIN): String {
        val current = read(ref)
        if (!expiresWithin(current, margin)) return current.accessToken
        return refreshUnderLock(ref, source) { locked -> expiresWithin(locked, margin) }
    }

    /**
     * Refreshes after the provider rejected [rejectedAccessToken] with `AUTH_EXPIRED`. If another
     * run already replaced that token, its new token is returned without calling the provider again.
     */
    fun refreshAfterRejection(ref: String, rejectedAccessToken: String, source: OAuthTokenSource): String =
        refreshUnderLock(ref, source) { locked -> locked.accessToken == rejectedAccessToken }

    /** Removes the grant. Revoking at the provider is the caller's step, before this one. */
    fun delete(ref: String): Boolean = tx.execute { repository.delete(idOf(ref)) } == true

    private fun refreshUnderLock(ref: String, source: OAuthTokenSource, stillNeeded: (Tokens) -> Boolean): String =
        tx.execute {
            val row = repository.lockForUpdate(idOf(ref)) ?: throw missing(ref)
            val locked = open(row)
            if (!stillNeeded(locked)) return@execute locked.accessToken // someone else refreshed meanwhile
            val refreshToken = locked.refreshToken
                ?: throw ProviderException(ProviderException.Category.AUTH_EXPIRED, "No refresh token is stored; reconnect the account")
            // invalid_grant arrives as AUTH_EXPIRED from the provider; the transaction rolls back.
            val fresh = source.refresh(refreshToken)
            // Providers usually keep the old refresh token; store it again when none came back.
            val updated = Tokens(fresh.accessToken, fresh.refreshToken ?: refreshToken, fresh.expiresAt)
            repository.update(seal(row.id, row.providerCode, updated, fresh.scopes ?: row.grantedScopes))
            updated.accessToken
        }!!

    private fun expiresWithin(tokens: Tokens, margin: Duration): Boolean =
        tokens.expiresAt != null && tokens.expiresAt.isBefore(Instant.now().plus(margin))

    private fun seal(id: UUID, providerCode: String, tokens: Tokens, scopes: String?): OAuthCredentialRepository.Row {
        val payload = json.writeValueAsBytes(
            mapOf("accessToken" to tokens.accessToken, "refreshToken" to tokens.refreshToken, "expiresAt" to tokens.expiresAt?.toString()),
        )
        val sealed = cipher.encrypt(payload, associatedData(id))
        payload.fill(0)
        return OAuthCredentialRepository.Row(id, providerCode, sealed.ciphertext, sealed.nonce, sealed.keyId, tokens.expiresAt, scopes)
    }

    private fun open(row: OAuthCredentialRepository.Row): Tokens {
        val payload = try {
            cipher.decrypt(row.ciphertext, row.nonce, row.keyId, associatedData(row.id))
        } catch (e: TokenCipher.DecryptionFailed) {
            // A lost or rotated key, or a modified row: the account has to be connected again.
            throw ProviderException(ProviderException.Category.AUTH_EXPIRED, "Stored token cannot be decrypted (${e.message}); reconnect the account")
        }
        try {
            val map = json.readTree(payload)
            return Tokens(
                map.path("accessToken").asText(),
                map.path("refreshToken").takeUnless { it.isNull || it.isMissingNode }?.asText(),
                map.path("expiresAt").takeUnless { it.isNull || it.isMissingNode }?.asText()?.let(Instant::parse),
            )
        } finally {
            payload.fill(0)
        }
    }

    private fun associatedData(id: UUID) = "oauth_credentials:$id".toByteArray()

    private fun idOf(ref: String): UUID = CredentialRef.idOf(ref) ?: throw IllegalArgumentException("Not an OAuth credential reference: $ref")

    private fun missing(ref: String) =
        ProviderException(ProviderException.Category.AUTH_EXPIRED, "No stored token for $ref; reconnect the account")

    companion object {
        val DEFAULT_MARGIN: Duration = Duration.ofMinutes(5)
    }
}

/**
 * Resolves `credential_ref` for the engine (ADR 0006): `oauth:<id>` decrypts to the access token;
 * no reference means no credentials (the mock). The refresh token never leaves the application layer.
 */
@Component
class EncryptedCredentialStore(private val tokens: TokenService) : CredentialStore {
    override fun resolve(credentialRef: String?): Credentials = when {
        credentialRef == null -> Credentials.NONE
        CredentialRef.idOf(credentialRef) != null -> Credentials(mapOf(ACCESS_TOKEN to tokens.read(credentialRef).accessToken))
        else -> throw IllegalStateException("Unknown credential reference format: $credentialRef")
    }

    companion object {
        /** Same key the providers read. */
        const val ACCESS_TOKEN = Credentials.ACCESS_TOKEN
    }
}
