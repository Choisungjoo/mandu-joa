package com.example.mandujoa.application.oauth

import com.example.mandujoa.application.credentials.CredentialRef
import com.example.mandujoa.application.credentials.TokenService
import com.example.mandujoa.application.sync.ProviderRegistry
import com.example.mandujoa.application.sync.RequestInfo
import com.example.mandujoa.config.GoogleProperties
import com.example.mandujoa.config.PollingProperties
import com.example.mandujoa.application.auth.userEvent
import com.example.mandujoa.persistence.audit.AuditEventRepository
import com.example.mandujoa.persistence.credentials.OAuthCredentialRepository
import com.example.mandujoa.persistence.credentials.OAuthStateRepository
import com.example.mandujoa.persistence.credentials.OAuthStateRepository.Take
import com.example.mandujoa.persistence.integration.ConnectedAccount
import com.example.mandujoa.persistence.integration.ConnectedAccountRepository
import com.example.mandujoa.persistence.organization.OrganizationRepository
import com.example.mandujoa.persistence.sync.PollingConfiguration
import com.example.mandujoa.persistence.sync.PollingConfigurationRepository
import com.example.mandujoa.persistence.sync.SyncStore
import com.example.mandujoa.provider.AccountDiscovery
import com.example.mandujoa.provider.OAuthConsent
import com.example.mandujoa.provider.OAuthTokenSource
import com.example.mandujoa.provider.ProviderAccount
import com.example.mandujoa.provider.ProviderException
import com.example.mandujoa.provider.TokenSet
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** Where `start` sends the browser, or why it cannot. */
data class OAuthStart(val redirectUrl: String?, val error: String? = null)

/** How a callback ended; the browser is sent back to the Connections screen with [status]. */
data class OAuthCallbackOutcome(val status: Status, val message: String, val accountsFound: Int = 0) {
    enum class Status { CONNECTED, FAILED }
}

data class DisconnectOutcome(val status: Status, val accountIds: List<UUID> = emptyList(), val message: String? = null) {
    enum class Status { DISCONNECTED, NOT_FOUND, ALREADY_DISCONNECTED, NOT_OAUTH }
}

/**
 * The Google OAuth connection flow (ADR 0006, section 4, amended for V9 `oauth_states`):
 *
 * - [start] stores a random `state` (hashed) and a PKCE verifier for 10 minutes and returns the
 *   consent-screen URL.
 * - [callback] takes that row once, exchanges the code, discovers the accounts the grant reaches,
 *   stores the tokens encrypted, and upserts `connected_accounts` with a `LOCATIONS` configuration;
 *   the polling engine does the rest.
 * - [disconnect] revokes the grant at Google, deletes the token row and marks every account that
 *   shares the grant `DISCONNECTED`, so retention purges their content.
 *
 * Every outcome is stored (`oauth_states`, shown on the Connections card) and audited
 * (`oauth.connect_started`, `oauth.connected`, `oauth.failed`, `oauth.disconnected`).
 * New connections belong to the signed-in user's organization (ADR 0009).
 */
@Service
class OAuthConnectService(
    private val registry: ProviderRegistry,
    private val settings: GoogleProperties,
    private val polling: PollingProperties,
    private val states: OAuthStateRepository,
    private val credentials: OAuthCredentialRepository,
    private val tokens: TokenService,
    private val organizations: OrganizationRepository,
    private val accounts: ConnectedAccountRepository,
    private val configurations: PollingConfigurationRepository,
    private val syncStore: SyncStore,
    private val auditEvents: AuditEventRepository,
    private val json: ObjectMapper,
    private val tx: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val random = SecureRandom()

    private class Google(val consent: OAuthConsent, val tokens: OAuthTokenSource, val discovery: AccountDiscovery)

    /** The Google provider when it is active and can run the flow. */
    private fun provider(): Google? {
        val p = registry.find(PROVIDER) ?: return null
        if (p !is OAuthConsent || p !is OAuthTokenSource || p !is AccountDiscovery) return null
        return Google(p, p, p)
    }

    fun start(request: RequestInfo): OAuthStart {
        val google = provider() ?: return OAuthStart(null, "Google Business Profile is not enabled (app.google.enabled)")
        // A new connection belongs to the signed-in user's organization (ADR 0009).
        val organizationId = request.actor?.organizationId ?: return OAuthStart(null, "Sign in to connect an account")
        val state = randomToken()
        val verifier = randomToken()
        val id = UUID.randomUUID()
        tx.executeWithoutResult {
            states.cleanup(KEEP_ATTEMPTS)
            states.insert(id, PROVIDER, organizationId, hash(state), verifier, Instant.now().plus(STATE_TTL))
        }
        audit(organizationId, "oauth.connect_started", "oauth_state", id, mapOf("provider" to PROVIDER), request)
        return OAuthStart(google.consent.authorizationUrl(state, challenge(verifier), settings.redirectUri))
    }

    /**
     * Handles Google's redirect. [error] is Google's `error` parameter (e.g. `access_denied` when
     * the user declined). Never throws: every failure is stored and returned.
     */
    fun callback(state: String?, code: String?, error: String?, request: RequestInfo): OAuthCallbackOutcome {
        if (state.isNullOrBlank()) return unattributed("state_missing", "The callback carried no state parameter", request)
        val taken = tx.execute { states.take(hash(state)) }!!
        when (taken.outcome) {
            Take.UNKNOWN -> return unattributed("state_unknown", "The state parameter does not match any started connection", request)
            Take.ALREADY_USED -> return failed(taken.id!!, taken.organizationId!!, "state_reused",
                "This connection link was already used; start again", request, record = false)
            Take.EXPIRED -> return failed(taken.id!!, taken.organizationId!!, "state_expired",
                "The connection was not completed within 10 minutes; start again", request, record = false)
            Take.OK -> Unit
        }
        val attemptId = taken.id!!
        val organizationId = taken.organizationId!!
        if (!error.isNullOrBlank()) return failed(attemptId, organizationId, error, "Google returned '$error'", request)
        if (code.isNullOrBlank()) return failed(attemptId, organizationId, "code_missing", "The callback carried no authorization code", request)
        val google = provider()
            ?: return failed(attemptId, organizationId, "provider_disabled", "Google Business Profile is not enabled", request)

        val tokenSet: TokenSet
        val found: List<ProviderAccount>
        try {
            tokenSet = google.tokens.exchangeCode(code, taken.codeVerifier!!, settings.redirectUri)
        } catch (e: RuntimeException) {
            val expired = (e as? ProviderException)?.category == ProviderException.Category.AUTH_EXPIRED
            val reason = if (expired) "invalid_grant" else "token_exchange_failed"
            return failed(attemptId, organizationId, reason, "Code exchange failed: ${e.message}", request)
        }
        try {
            found = discover(google.discovery, tokenSet.accessToken)
        } catch (e: RuntimeException) {
            revokeQuietly(google.tokens, tokenSet)
            return failed(attemptId, organizationId, "discovery_failed", "Account discovery failed: ${e.message}", request)
        }
        if (found.isEmpty()) {
            revokeQuietly(google.tokens, tokenSet)
            return failed(attemptId, organizationId, "no_accounts", "The Google user can reach no Business Profile accounts", request)
        }

        return try {
            // One transaction: a grant is never stored without the accounts that use it.
            tx.executeWithoutResult {
                val connected = upsertAccounts(organizationId, found, tokens.store(PROVIDER, tokenSet), tokenSet.scopes)
                states.finish(attemptId, "CONNECTED", null, null, found.size)
                audit(organizationId, "oauth.connected", "oauth_state", attemptId,
                    mapOf("provider" to PROVIDER, "accounts" to found.map { it.externalAccountId }, "accountIds" to connected), request)
            }
            OAuthCallbackOutcome(OAuthCallbackOutcome.Status.CONNECTED, "Connected ${found.size} Google account(s)", found.size)
        } catch (e: RuntimeException) {
            log.warn("Storing the Google connection {} failed", attemptId, e)
            failed(attemptId, organizationId, "store_failed", "Saving the connection failed: ${e.message ?: e::class.simpleName}", request)
        }
    }

    /**
     * Disconnects [accountId] and every account that shares its grant (one Google sign-in reaches
     * them all, and revoking ends it for all of them).
     */
    fun disconnect(accountId: UUID, request: RequestInfo): DisconnectOutcome {
        val account = accounts.findById(accountId).orElse(null) ?: return DisconnectOutcome(DisconnectOutcome.Status.NOT_FOUND)
        if (account.status == ConnectedAccount.Status.DISCONNECTED) return DisconnectOutcome(DisconnectOutcome.Status.ALREADY_DISCONNECTED, listOf(accountId))
        val ref = account.credentialRef
        val credentialId = ref?.let(CredentialRef::idOf)
            ?: return DisconnectOutcome(DisconnectOutcome.Status.NOT_OAUTH, listOf(accountId), "This account has no OAuth grant to disconnect")

        // Revoke first (ADR 0006, section 3). A failure is recorded but does not keep the account connected.
        val revokeError = revoke(account.providerCode, ref)
        val now = Instant.now()
        val affected = tx.execute {
            val sharing = accounts.findByCredentialRef(ref).filter { it.status != ConnectedAccount.Status.DISCONNECTED }
            sharing.forEach { it.disconnect(now); it.credentialRef = null }
            accounts.saveAll(sharing)
            accounts.flush()
            credentials.deleteIfUnreferenced(credentialId)
            sharing
        }!!
        affected.forEach {
            audit(it.organization.id, "oauth.disconnected", "connected_account", it.id,
                mapOf("provider" to it.providerCode, "revoked" to (revokeError == null), "revokeError" to revokeError), request)
        }
        val message = if (revokeError == null) "Disconnected ${affected.size} account(s); access revoked at the provider"
        else "Disconnected ${affected.size} account(s), but revoking at the provider failed: $revokeError"
        return DisconnectOutcome(DisconnectOutcome.Status.DISCONNECTED, affected.map { it.id }, message)
    }

    // --- Steps -------------------------------------------------------------------------------

    private fun discover(discovery: AccountDiscovery, accessToken: String): List<ProviderAccount> {
        val all = mutableListOf<ProviderAccount>()
        var pageToken: String? = null
        var pages = 0
        do {
            val page = discovery.listAccounts(accessToken, pageToken)
            all += page.items
            pageToken = page.nextPageToken
        } while (pageToken != null && ++pages < MAX_ACCOUNT_PAGES)
        return all.distinctBy { it.externalAccountId }
    }

    private fun upsertAccounts(organizationId: UUID, found: List<ProviderAccount>, ref: String, scopes: String?): List<UUID> {
        val organization = organizations.getReferenceById(organizationId)
        val now = Instant.now()
        val replacedRefs = mutableSetOf<String>()
        val restarting = mutableSetOf<ConnectedAccount>()
        val saved = found.map { p ->
            val account = accounts.findByOrganizationIdAndProviderCodeAndExternalAccountId(organizationId, PROVIDER, p.externalAccountId)
                .orElseGet { ConnectedAccount(organization, PROVIDER, p.externalAccountId) }
            account.credentialRef?.takeIf { it != ref }?.let(replacedRefs::add)
            // Asked before reconnect() makes it ACTIVE. A new account is ACTIVE already and has nothing to restart.
            if (account.status != ConnectedAccount.Status.ACTIVE) restarting += account
            account.reconnect(now)
            account.credentialRef = ref
            p.name?.let { account.displayName = it }
            p.type?.let { account.accountType = it.take(50) }
            scopes?.let { account.grantedScopes = it }
            accounts.save(account)
        }
        accounts.flush()
        saved.forEach { account ->
            if (configurations.findByConnectedAccountId(account.id).none { it.resourceType == PollingConfiguration.ResourceType.LOCATIONS }) {
                configurations.save(PollingConfiguration.forAccount(account).apply { intervalSeconds = polling.defaultInterval.seconds.toInt() })
            }
        }
        // Retention may have purged their reviews, and an incremental sync would not fetch those again.
        restarting.forEach { syncStore.restartFromBeginning(it.id) }
        // A reconnect replaces the old grant; drop it once nothing points at it.
        replacedRefs.mapNotNull(CredentialRef::idOf).forEach { credentials.deleteIfUnreferenced(it) }
        return saved.map { it.id }
    }

    /** Revokes the refresh token (which ends the whole grant); returns an error text or null. */
    private fun revoke(providerCode: String, ref: String): String? {
        val source = registry.find(providerCode) as? OAuthTokenSource ?: return "provider $providerCode is not active"
        return try {
            val stored = tokens.read(ref)
            source.revoke(stored.refreshToken ?: stored.accessToken)
            null
        } catch (e: ProviderException) {
            e.message ?: e.category.name
        } catch (e: RuntimeException) {
            e.message ?: e::class.simpleName
        }
    }

    private fun revokeQuietly(source: OAuthTokenSource, tokenSet: TokenSet) {
        try {
            source.revoke(tokenSet.refreshToken ?: tokenSet.accessToken)
        } catch (e: RuntimeException) {
            log.warn("Revoking an unused Google grant failed: {}", e.message)
        }
    }

    private fun failed(
        attemptId: UUID, organizationId: UUID, code: String, message: String, request: RequestInfo, record: Boolean = true,
    ): OAuthCallbackOutcome {
        if (record) states.finish(attemptId, "FAILED", code, message, null)
        audit(organizationId, "oauth.failed", "oauth_state", attemptId, mapOf("provider" to PROVIDER, "error" to code, "message" to message), request)
        return OAuthCallbackOutcome(OAuthCallbackOutcome.Status.FAILED, message)
    }

    /**
     * A callback that matches no stored attempt is still audited. Anyone can send one, signed in or
     * not, so it belongs to the signed-in user's organization or to none, and creates nothing.
     */
    private fun unattributed(code: String, message: String, request: RequestInfo): OAuthCallbackOutcome {
        audit(request.actor?.organizationId, "oauth.failed", null, null, mapOf("provider" to PROVIDER, "error" to code, "message" to message), request)
        return OAuthCallbackOutcome(OAuthCallbackOutcome.Status.FAILED, message)
    }

    private fun audit(organizationId: UUID?, action: String, entityType: String?, entityId: UUID?, details: Map<String, Any?>, request: RequestInfo) {
        auditEvents.save(userEvent(organizationId, request, action, entityType, entityId,
            json.writeValueAsString(details + ("at" to Instant.now().toString()))))
    }

    private fun randomToken(): String = ByteArray(32).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    companion object {
        const val PROVIDER = "GOOGLE_BUSINESS_PROFILE"
        val STATE_TTL: Duration = Duration.ofMinutes(10)
        /** Finished attempts stay visible on the Connections card this long. */
        val KEEP_ATTEMPTS: Duration = Duration.ofDays(7)
        private const val MAX_ACCOUNT_PAGES = 50

        fun hash(state: String): String =
            MessageDigest.getInstance("SHA-256").digest(state.toByteArray()).joinToString("") { "%02x".format(it) }

        /** PKCE S256: base64url(SHA-256(verifier)) without padding (RFC 7636). */
        fun challenge(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    }
}
