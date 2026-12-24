package com.example.mandujoa.api.sync

import com.example.mandujoa.PostgresTestConfiguration
import com.example.mandujoa.SignedInTestConfiguration
import com.example.mandujoa.application.sync.SyncEngine
import com.example.mandujoa.application.sync.SyncTrigger
import com.example.mandujoa.persistence.integration.ConnectedAccount
import com.example.mandujoa.persistence.integration.ConnectedAccountRepository
import com.example.mandujoa.persistence.organization.Organization
import com.example.mandujoa.persistence.organization.OrganizationRepository
import com.example.mandujoa.persistence.sync.PollingConfiguration
import com.example.mandujoa.persistence.sync.PollingConfigurationRepository
import com.example.mandujoa.persistence.sync.SyncStore
import com.example.mandujoa.provider.ProviderException.Category
import com.example.mandujoa.provider.mock.MockProvider
import org.assertj.core.api.Assertions.assertThat
import org.hamcrest.Matchers.hasItem
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

/** "Sync now", "Test connection" and the Connections card data (ADR 0005, section 3). */
@SpringBootTest(properties = ["app.provider.mode=mock", "app.polling.enabled=false"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class, SignedInTestConfiguration::class)
class SyncControllerTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val engine: SyncEngine,
    @Autowired private val store: SyncStore,
    @Autowired private val tx: TransactionTemplate,
    @Autowired private val mock: MockProvider,
    @Autowired private val organizations: OrganizationRepository,
    @Autowired private val accounts: ConnectedAccountRepository,
    @Autowired private val configurations: PollingConfigurationRepository,
    @Autowired private val jdbc: JdbcTemplate,
) {
    private inner class Fixture {
        val externalAccountId = "acc-${UUID.randomUUID()}"
        val account: ConnectedAccount
        val locationsConfig: UUID

        init {
            val org = organizations.save(Organization("Org $externalAccountId", externalAccountId))
            account = accounts.save(ConnectedAccount(org, MockProvider.CODE, externalAccountId))
            locationsConfig = configurations.save(PollingConfiguration.forAccount(account)).id
        }
    }

    private fun waitForRun(configurationId: UUID, trigger: String): String {
        val deadline = Instant.now().plusSeconds(20)
        while (Instant.now().isBefore(deadline)) {
            val status = jdbc.queryForList(
                """
                SELECT status FROM sync_runs WHERE polling_configuration_id = ? AND trigger_type = ? AND finished_at IS NOT NULL
                ORDER BY started_at DESC LIMIT 1
                """.trimIndent(),
                String::class.java, configurationId, trigger,
            ).firstOrNull()
            if (status != null) return status
            Thread.sleep(100)
        }
        error("No finished $trigger run for $configurationId")
    }

    private fun lastAudit(entityId: UUID): Map<String, Any?> = jdbc.queryForMap(
        """
        SELECT actor_type, actor_label, action, ip_address, user_agent, changes::text AS changes
        FROM audit_events WHERE entity_id = ? ORDER BY occurred_at DESC LIMIT 1
        """.trimIndent(),
        entityId,
    )

    @Test
    fun `sync now starts a manual run in the background and records who asked`() {
        val f = Fixture()

        mvc.post("/api/sync/configurations/${f.locationsConfig}") {
            header("User-Agent", "test-browser")
            header("X-Real-IP", "203.0.113.7")
        }.andExpect {
            status { isAccepted() }
            jsonPath("$.status") { value("STARTED") }
        }

        assertThat(waitForRun(f.locationsConfig, "MANUAL")).isEqualTo("SUCCEEDED")
        assertThat(lastAudit(f.locationsConfig))
            .containsEntry("actor_type", "USER")
            .containsEntry("actor_label", SignedInTestConfiguration.OWNER_EMAIL)
            .containsEntry("action", "sync.manual_requested")
            .containsEntry("ip_address", "203.0.113.7")
            .containsEntry("user_agent", "test-browser")
        // jsonb normalises the spacing, so match the value rather than the exact text.
        assertThat(lastAudit(f.locationsConfig)["changes"] as String).containsPattern("\"result\":\\s*\"started\"")
    }

    @Test
    fun `sync now answers 409 while the connection is already syncing, and records the refusal`() {
        val f = Fixture()
        assertThat(tx.execute { store.claim(f.locationsConfig, "other-instance", 300, requireDue = false) }).isTrue()

        mvc.post("/api/sync/configurations/${f.locationsConfig}").andExpect {
            status { isConflict() }
            jsonPath("$.status") { value("ALREADY_RUNNING") }
        }
        assertThat(lastAudit(f.locationsConfig)["changes"] as String).contains("already_running")
        tx.executeWithoutResult { store.release(f.locationsConfig, "other-instance") }
    }

    @Test
    fun `sync now refuses a disconnected account and unknown configurations`() {
        val f = Fixture()
        f.account.disconnect(Instant.now())
        accounts.save(f.account)

        mvc.post("/api/sync/configurations/${f.locationsConfig}").andExpect {
            status { isConflict() }
            jsonPath("$.status") { value("DISCONNECTED") }
        }
        mvc.post("/api/sync/configurations/${UUID.randomUUID()}").andExpect { status { isNotFound() } }
    }

    @Test
    fun `test connection stores the provider's answer on the account`() {
        val f = Fixture()
        mock.remote.failNext(Category.AUTH_EXPIRED)
        engine.sync(f.locationsConfig, SyncTrigger.MANUAL) // the token expires during this run

        mvc.post("/api/sync/accounts/${f.account.id}/check").andExpect {
            status { isOk() }
            jsonPath("$.state") { value("REAUTH_REQUIRED") }
        }

        mock.remote.restoreAuth(f.externalAccountId)
        mvc.post("/api/sync/accounts/${f.account.id}/check").andExpect {
            status { isOk() }
            jsonPath("$.state") { value("ACTIVE") }
        }
        val account = jdbc.queryForMap("SELECT status, last_checked_at FROM connected_accounts WHERE id = ?", f.account.id)
        assertThat(account["status"]).isEqualTo("ACTIVE")
        assertThat(account["last_checked_at"]).isNotNull()
        assertThat(lastAudit(f.account.id)).containsEntry("action", "connection.check_requested")
            .containsEntry("actor_label", SignedInTestConfiguration.OWNER_EMAIL)
        mvc.post("/api/sync/accounts/${UUID.randomUUID()}/check").andExpect { status { isNotFound() } }
    }

    @Test
    fun `the connections card lists accounts, their configurations and recent runs`() {
        val f = Fixture()
        engine.sync(f.locationsConfig, SyncTrigger.MANUAL)

        mvc.get("/api/sync/connections").andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
            jsonPath("$.accounts[*].account.externalAccountId") { value(hasItem(f.externalAccountId)) }
            jsonPath("$.accounts[?(@.account.externalAccountId == '${f.externalAccountId}')].account.providerName") {
                value(hasItem("Mock provider"))
            }
            // LOCATIONS plus a REVIEWS and an INTERACTIONS configuration per discovered location.
            jsonPath("$.accounts[?(@.account.externalAccountId == '${f.externalAccountId}')].configurations.length()") {
                value(hasItem(5))
            }
            jsonPath("$.recentRuns[?(@.accountId == '${f.account.id}')].status") { value(hasItem("SUCCEEDED")) }
            // The new location syncs have not run, the account itself has.
            jsonPath("$.accounts[?(@.account.id == '${f.account.id}')].state") { value(hasItem("CONNECTED")) }
            jsonPath("$.recentProblems[?(@.accountId == '${f.account.id}')]") { isEmpty() }
        }
    }

    @Test
    fun `each account carries its state, its own runs and this week's problems`() {
        val quiet = Fixture()
        val f = Fixture()
        val path = "$.accounts[?(@.account.id == '${f.account.id}')]"
        mvc.get("/api/sync/connections").andExpect { jsonPath("$path.state") { value(hasItem("FIRST_CHECK")) } }
        engine.sync(quiet.locationsConfig, SyncTrigger.MANUAL)
        repeat(20) { engine.sync(f.locationsConfig, SyncTrigger.MANUAL) }

        mock.remote.failNext(Category.AUTH_EXPIRED)
        engine.sync(f.locationsConfig, SyncTrigger.MANUAL)
        jdbc.update(
            "INSERT INTO sync_errors (organization_id, connected_account_id, message, occurred_at) SELECT organization_id, id, 'long ago', now() - interval '8 days' FROM connected_accounts WHERE id = ?",
            f.account.id,
        )

        mvc.get("/api/sync/connections").andExpect {
            jsonPath("$path.state") { value(hasItem("RECONNECT")) }
            jsonPath("$path.lastSuccessAt") { value(hasItem(org.hamcrest.Matchers.notNullValue())) }
            // Twenty runs of one account do not push out the only run of another.
            jsonPath("$.recentRuns[?(@.accountId == '${f.account.id}')]") { value(org.hamcrest.Matchers.hasSize<Any>(15)) }
            jsonPath("$.recentRuns[?(@.accountId == '${quiet.account.id}')]") { value(org.hamcrest.Matchers.hasSize<Any>(1)) }
            jsonPath("$.recentProblems[?(@.accountId == '${f.account.id}')]") { value(org.hamcrest.Matchers.hasSize<Any>(1)) }
            jsonPath("$.recentProblems[?(@.message == 'long ago')]") { isEmpty() }
        }
    }
}
