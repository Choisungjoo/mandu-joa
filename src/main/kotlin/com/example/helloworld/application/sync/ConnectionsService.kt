package com.example.helloworld.application.sync

import com.example.helloworld.persistence.audit.AuditEvent
import com.example.helloworld.persistence.audit.AuditEventRepository
import com.example.helloworld.persistence.credentials.OAuthStateRepository
import com.example.helloworld.persistence.sync.SyncStore
import com.example.helloworld.provider.ConnectionStatus
import com.example.helloworld.provider.OAuthConsent
import com.example.helloworld.application.credentials.ProviderCredentials
import com.example.helloworld.provider.ProviderException
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.TaskExecutor
import org.springframework.core.task.TaskRejectedException
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

/** Who asked, for the audit trail. There is no login yet (ADR 0005, section 3). */
data class RequestInfo(val ipAddress: String?, val userAgent: String?, val requestId: String? = null)

/** The Connections card: accounts, their configurations, and recent runs. */
data class ConnectionsView(
    val accounts: List<AccountView>,
    val recentRuns: List<SyncStore.RunRow>,
    /** True when "Connect Google account" can start the OAuth flow (ADR 0006, section 7). */
    val googleConnectAvailable: Boolean = false,
    /** Recent OAuth connection attempts and how they ended (`oauth_states`). */
    val oauthAttempts: List<OAuthStateRepository.Attempt> = emptyList(),
) {
    data class AccountView(val account: SyncStore.AccountRow, val configurations: List<SyncStore.ConfigurationRow>)
}

data class ManualSyncOutcome(val status: Status, val configurationId: UUID) {
    enum class Status { STARTED, ALREADY_RUNNING, NOT_FOUND, DISCONNECTED, BUSY }
}

data class ConnectionCheckOutcome(val status: Status, val accountId: UUID, val state: String? = null, val message: String? = null) {
    enum class Status { CHECKED, NOT_FOUND, DISCONNECTED }
}

/**
 * The actions and data behind the Connections card (ADR 0005, sections 1 and 3): "Sync now",
 * "Test connection" and the overview. Each action is a user action, so it is recorded in
 * `audit_events`; the actor is `anonymous (no login)` until the login ticket.
 */
@Service
class ConnectionsService(
    private val engine: SyncEngine,
    private val store: SyncStore,
    private val registry: ProviderRegistry,
    private val credentials: ProviderCredentials,
    private val oauthStates: OAuthStateRepository,
    private val auditEvents: AuditEventRepository,
    private val json: ObjectMapper,
    private val tx: TransactionTemplate,
    @Qualifier("applicationTaskExecutor") private val executor: TaskExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun connections(): ConnectionsView {
        val accounts = store.accountRows(MAX_ACCOUNTS)
        val configurations = store.configurationRows(accounts.map { it.id }).groupBy { it.accountId }
        return ConnectionsView(
            accounts.map { ConnectionsView.AccountView(it, configurations[it.id].orEmpty()) },
            store.recentRuns(RECENT_RUNS),
            googleConnectAvailable = registry.find(GOOGLE) is OAuthConsent,
            oauthAttempts = oauthStates.recent(OAUTH_ATTEMPTS),
        )
    }

    /**
     * Starts a manual run. The lease is claimed here, so a running connection is reported at once;
     * the run itself continues in the background and records its own outcome.
     */
    fun requestSync(configurationId: UUID, request: RequestInfo): ManualSyncOutcome {
        val outcome = engine.claim(configurationId, SyncTrigger.MANUAL).fold(
            { claimed ->
                try {
                    executor.execute { engine.execute(claimed) }
                    audit(claimed.organizationId, "sync.manual_requested", "polling_configuration", configurationId, "started", request)
                    ManualSyncOutcome(ManualSyncOutcome.Status.STARTED, configurationId)
                } catch (e: TaskRejectedException) {
                    log.warn("Manual sync {} could not be queued", configurationId, e)
                    engine.abandon(claimed)
                    ManualSyncOutcome(ManualSyncOutcome.Status.BUSY, configurationId)
                }
            },
            { refused ->
                val status = when (refused.status) {
                    SyncResult.Status.NOT_FOUND -> ManualSyncOutcome.Status.NOT_FOUND
                    SyncResult.Status.DISCONNECTED -> ManualSyncOutcome.Status.DISCONNECTED
                    else -> ManualSyncOutcome.Status.ALREADY_RUNNING
                }
                if (status != ManualSyncOutcome.Status.NOT_FOUND) {
                    store.context(configurationId)?.let {
                        audit(it.organizationId, "sync.manual_requested", "polling_configuration", configurationId,
                            status.name.lowercase(), request)
                    }
                }
                ManualSyncOutcome(status, configurationId)
            },
        )
        return outcome
    }

    /** Runs the provider's connection check now and stores the result on the account. */
    fun checkConnection(accountId: UUID, request: RequestInfo): ConnectionCheckOutcome {
        val account = store.account(accountId) ?: return ConnectionCheckOutcome(ConnectionCheckOutcome.Status.NOT_FOUND, accountId)
        if (account.status == "DISCONNECTED") {
            audit(account.organizationId, "connection.check_requested", "connected_account", accountId, "disconnected", request)
            return ConnectionCheckOutcome(ConnectionCheckOutcome.Status.DISCONNECTED, accountId, account.status)
        }
        val status = check(account)
        tx.executeWithoutResult { store.updateAccountStatus(accountId, status.state.name) }
        audit(account.organizationId, "connection.check_requested", "connected_account", accountId, status.state.name.lowercase(), request)
        return ConnectionCheckOutcome(ConnectionCheckOutcome.Status.CHECKED, accountId, status.state.name, status.message)
    }

    private fun check(account: SyncStore.Account): ConnectionStatus {
        val provider = registry.find(account.providerCode)
            ?: return ConnectionStatus(ConnectionStatus.State.ERROR, "No provider is active for ${account.providerCode}")
        return try {
            // Same refresh-and-retry-once as a sync run (ADR 0006, section 3).
            credentials.session(provider, account.id, account.externalAccountId, account.credentialRef)
                .call { provider.checkConnection(it) }
        } catch (e: ProviderException) {
            val state = if (e.category == ProviderException.Category.AUTH_EXPIRED) ConnectionStatus.State.REAUTH_REQUIRED
            else ConnectionStatus.State.ERROR
            ConnectionStatus(state, e.message)
        } catch (e: RuntimeException) {
            ConnectionStatus(ConnectionStatus.State.ERROR, e.message ?: e::class.simpleName)
        }
    }

    private fun audit(organizationId: UUID, action: String, entityType: String, entityId: UUID, result: String, request: RequestInfo) {
        val details = json.writeValueAsString(mapOf("result" to result, "requestedAt" to Instant.now().toString()))
        auditEvents.save(
            AuditEvent.byUser(organizationId, null, ANONYMOUS, action, entityType, entityId, details)
                .withRequest(request.ipAddress, request.userAgent?.take(512), request.requestId),
        )
    }

    companion object {
        /** Actor label until the login ticket replaces it. */
        const val ANONYMOUS = "anonymous (no login)"
        private const val MAX_ACCOUNTS = 100
        private const val RECENT_RUNS = 10
        private const val OAUTH_ATTEMPTS = 5
        private const val GOOGLE = "GOOGLE_BUSINESS_PROFILE"
    }
}
