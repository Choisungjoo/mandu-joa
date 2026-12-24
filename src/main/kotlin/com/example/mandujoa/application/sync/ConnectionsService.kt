package com.example.mandujoa.application.sync

import com.example.mandujoa.application.auth.Actor
import com.example.mandujoa.application.auth.userEvent
import com.example.mandujoa.persistence.audit.AuditEventRepository
import com.example.mandujoa.persistence.credentials.OAuthStateRepository
import com.example.mandujoa.persistence.sync.SyncStore
import com.example.mandujoa.provider.ConnectionStatus
import com.example.mandujoa.provider.OAuthConsent
import com.example.mandujoa.application.credentials.ProviderCredentials
import com.example.mandujoa.provider.ProviderException
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.TaskExecutor
import org.springframework.core.task.TaskRejectedException
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

/** Who asked, for the audit trail: the signed-in user (ADR 0009 §5) and where the request came from. */
data class RequestInfo(
    val ipAddress: String?,
    val userAgent: String?,
    val requestId: String? = null,
    val actor: Actor? = null,
)

/** The Connections card: accounts, their configurations, and recent runs. */
data class ConnectionsView(
    val accounts: List<AccountView>,
    val recentRuns: List<SyncStore.RunRow>,
    /** True when "Connect Google account" can start the OAuth flow (ADR 0006, section 7). */
    val googleConnectAvailable: Boolean = false,
    /** Recent OAuth connection attempts and how they ended (`oauth_states`). */
    val oauthAttempts: List<OAuthStateRepository.Attempt> = emptyList(),
    /** Failed syncs of the last 7 days, the newest few per account. */
    val recentProblems: List<SyncStore.ProblemRow> = emptyList(),
) {
    /** How an account is doing, decided here so the menu, the Overview and Connections agree. */
    enum class State { CONNECTED, FIRST_CHECK, RECONNECT, FAILING, DISCONNECTED }

    /**
     * One account with what may be done to it, decided here (ADR 0010 §2): the screen shows
     * Reconnect and Disconnect only when these say so.
     */
    data class AccountView(
        val account: SyncStore.AccountRow,
        val configurations: List<SyncStore.ConfigurationRow>,
        val state: State,
        /**
         * The oldest last success among the syncs that run, so one silent location cannot hide behind
         * the others; null before the first success.
         */
        val lastSuccessAt: Instant?,
        val canReconnect: Boolean = false,
        val canDisconnect: Boolean = false,
    )
}

/**
 * How a page looks in the menu (ADR 0010 §4): a tint when it needs the user, decided on the server.
 * `FAILED` (red) beats `ATTENTION` (yellow); null is no tint. `ANSWER` (the accent colour) marks the
 * Inbox while something waits for a reply.
 */
data class NavStatus(val connections: PageStatus, val inbox: InboxStatus = InboxStatus(null)) {
    /** No count: stored reviews are not counted (ADR 0012 §5). */
    data class InboxStatus(val tone: Tone?)
    data class PageStatus(val tone: Tone?, val count: Int)
    enum class Tone { ANSWER, ATTENTION, FAILED }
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
 * `audit_events` with the signed-in user as the actor (ADR 0009 §5).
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
        val connectAvailable = registry.find(GOOGLE) is OAuthConsent
        return ConnectionsView(
            accounts.map {
                ConnectionsView.AccountView(
                    it, configurations[it.id].orEmpty(), state(it, configurations[it.id].orEmpty()),
                    lastSuccessAt = lastSuccess(configurations[it.id].orEmpty()),
                    // Only OAuth accounts (Google) can be reconnected or disconnected (ADR 0006 §4).
                    canReconnect = it.providerCode == GOOGLE && it.status != ACTIVE && connectAvailable,
                    canDisconnect = it.providerCode == GOOGLE && it.status != DISCONNECTED,
                )
            },
            store.recentRuns(accounts.map { it.id }, RECENT_RUNS),
            googleConnectAvailable = connectAvailable,
            oauthAttempts = oauthStates.recent(OAUTH_ATTEMPTS),
            recentProblems = store.recentProblems(accounts.map { it.id }, PROBLEM_DAYS, PROBLEMS),
        )
    }

    /**
     * The Connections page's tint: red when a connected account is in error or one of its syncs keeps
     * failing, yellow when an account needs to be reconnected. The count is the accounts concerned.
     * An account that needs reconnecting is only yellow: its failed syncs are the same problem. Syncs of
     * a location that is no longer active do not count: they never run again, so they stay as they were.
     */
    fun navStatus(): NavStatus {
        val accounts = store.accountRows(MAX_ACCOUNTS).filter { it.status != DISCONNECTED }
        val configurations = store.configurationRows(accounts.map { it.id }).groupBy { it.accountId }
        val states = accounts.map { state(it, configurations[it.id].orEmpty()) }
        val failed = states.filter { it == ConnectionsView.State.FAILING }
        val attention = states.filter { it == ConnectionsView.State.RECONNECT }
        val tone = when {
            failed.isNotEmpty() -> NavStatus.Tone.FAILED
            attention.isNotEmpty() -> NavStatus.Tone.ATTENTION
            else -> null
        }
        return NavStatus(NavStatus.PageStatus(tone, failed.size + attention.size))
    }

    private fun state(account: SyncStore.AccountRow, configurations: List<SyncStore.ConfigurationRow>): ConnectionsView.State = when {
        account.status == DISCONNECTED -> ConnectionsView.State.DISCONNECTED
        account.status == REAUTH_REQUIRED -> ConnectionsView.State.RECONNECT
        account.status == ERROR || configurations.any(::keepsFailing) -> ConnectionsView.State.FAILING
        lastSuccess(configurations) == null -> ConnectionsView.State.FIRST_CHECK
        else -> ConnectionsView.State.CONNECTED
    }

    private fun lastSuccess(configurations: List<SyncStore.ConfigurationRow>): Instant? =
        configurations.filter(::runs).mapNotNull { it.lastSuccessAt }.minOrNull()

    private fun keepsFailing(c: SyncStore.ConfigurationRow): Boolean = runs(c) && c.consecutiveFailures > 0

    private fun runs(c: SyncStore.ConfigurationRow): Boolean =
        c.enabled && (c.locationStatus == null || c.locationStatus == ACTIVE)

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
                    audit(claimed.organizationId, "sync.manual_requested", "polling_configuration", configurationId, "busy", request)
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
        auditEvents.save(userEvent(organizationId, request, action, entityType, entityId, details))
    }

    companion object {
        private const val MAX_ACCOUNTS = 100
        private const val RECENT_RUNS = 15
        private const val PROBLEM_DAYS = 7
        private const val PROBLEMS = 5
        private const val OAUTH_ATTEMPTS = 5
        private const val GOOGLE = "GOOGLE_BUSINESS_PROFILE"
        private const val ACTIVE = "ACTIVE"
        private const val DISCONNECTED = "DISCONNECTED"
        private const val ERROR = "ERROR"
        private const val REAUTH_REQUIRED = "REAUTH_REQUIRED"
    }
}
