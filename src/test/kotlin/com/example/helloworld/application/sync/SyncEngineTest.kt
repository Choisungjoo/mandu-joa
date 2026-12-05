package com.example.helloworld.application.sync

import com.example.helloworld.PostgresTestConfiguration
import com.example.helloworld.persistence.integration.ConnectedAccount
import com.example.helloworld.persistence.integration.ConnectedAccountRepository
import com.example.helloworld.persistence.organization.Organization
import com.example.helloworld.persistence.organization.OrganizationRepository
import com.example.helloworld.persistence.sync.PollingConfiguration
import com.example.helloworld.persistence.sync.PollingConfigurationRepository
import com.example.helloworld.persistence.sync.SyncStore
import com.example.helloworld.provider.ProviderException.Category
import com.example.helloworld.provider.mock.MockProvider
import com.example.helloworld.provider.mock.MockRemote
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The polling engine against real PostgreSQL and the mock provider (ADR 0005, Ticket 3).
 * Scheduled polling is off here (Surefire default), so every run is started by the test.
 */
@SpringBootTest(
    properties = [
        "app.provider.mode=mock",
        // Google stays off here, so an account for it shows the "no provider is active" failure.
        "app.google.enabled=false",
        "app.mock.page-size=2",
        "app.polling.enabled=false",
        "app.polling.overlap-seconds=0",
    ],
)
@Import(PostgresTestConfiguration::class)
class SyncEngineTest(
    @Autowired private val engine: SyncEngine,
    @Autowired private val polling: PollingService,
    @Autowired private val store: SyncStore,
    @Autowired private val tx: TransactionTemplate,
    @Autowired private val mock: MockProvider,
    @Autowired private val organizations: OrganizationRepository,
    @Autowired private val accounts: ConnectedAccountRepository,
    @Autowired private val configurations: PollingConfigurationRepository,
    @Autowired private val jdbc: JdbcTemplate,
) {
    private val remote: MockRemote get() = mock.remote

    /** A fresh organization and mock account, so tests never share data. */
    private inner class Fixture(provider: String = MockProvider.CODE) {
        val externalAccountId = "acc-${UUID.randomUUID()}"
        val accountId: UUID
        val locationsConfig: UUID

        init {
            val org = organizations.save(Organization("Org $externalAccountId", externalAccountId))
            val account = accounts.save(ConnectedAccount(org, provider, externalAccountId))
            accountId = account.id
            locationsConfig = configurations.save(PollingConfiguration.forAccount(account)).id
        }

        val firstLocation get() = remote.locationIds(externalAccountId).first()

        fun configFor(resourceType: String, externalLocationId: String = firstLocation): UUID = jdbc.queryForObject(
            """
            SELECT c.id FROM polling_configurations c JOIN business_locations l ON l.id = c.location_id
            WHERE c.connected_account_id = ? AND c.resource_type = ? AND l.external_location_id = ?
            """.trimIndent(),
            UUID::class.java, accountId, resourceType, externalLocationId,
        )!!

        fun reviewCount(): Int = jdbc.queryForObject(
            "SELECT count(*) FROM reviews r JOIN business_locations l ON l.id = r.location_id WHERE l.connected_account_id = ?",
            Int::class.java, accountId,
        )!!

        fun distinctReviewIds(): Int = jdbc.queryForObject(
            """
            SELECT count(DISTINCT r.external_review_id) FROM reviews r
            JOIN business_locations l ON l.id = r.location_id WHERE l.connected_account_id = ?
            """.trimIndent(),
            Int::class.java, accountId,
        )!!

        fun accountStatus(): String = jdbc.queryForObject("SELECT status FROM connected_accounts WHERE id = ?", String::class.java, accountId)!!

        /** Discovers locations and returns the first location's REVIEWS configuration. */
        fun discover(): UUID {
            assertThat(engine.sync(locationsConfig, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)
            return configFor("REVIEWS")
        }
    }

    private fun config(id: UUID): Map<String, Any?> = jdbc.queryForMap(
        """
        SELECT consecutive_failures, last_success_at, lease_owner,
               EXTRACT(EPOCH FROM next_run_at - now()) AS next_in_seconds
        FROM polling_configurations WHERE id = ?
        """.trimIndent(),
        id,
    )

    private fun nextRunInSeconds(id: UUID) = (config(id)["next_in_seconds"] as Number).toDouble()

    private fun lastError(configId: UUID): Map<String, Any?> = jdbc.queryForMap(
        """
        SELECT e.error_code, e.http_status, e.retryable, r.status AS run_status FROM sync_errors e
        JOIN sync_runs r ON r.id = e.sync_run_id
        WHERE r.polling_configuration_id = ? ORDER BY e.occurred_at DESC LIMIT 1
        """.trimIndent(),
        configId,
    )

    @Test
    fun `acceptance - the mock generates and updates reviews, and repeated syncs store them without duplicates`() {
        val f = Fixture()

        val discovery = engine.sync(f.locationsConfig, SyncTrigger.MANUAL)
        assertThat(discovery.status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(discovery.counts.created).isEqualTo(2)
        // Each discovered location gets a REVIEWS and an INTERACTIONS configuration, once.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM polling_configurations WHERE connected_account_id = ? AND location_id IS NOT NULL", Int::class.java, f.accountId)).isEqualTo(4)
        assertThat(engine.sync(f.locationsConfig, SyncTrigger.MANUAL).counts.created).isZero()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM polling_configurations WHERE connected_account_id = ? AND location_id IS NOT NULL", Int::class.java, f.accountId)).isEqualTo(4)

        val reviews = f.configFor("REVIEWS")
        val initial = engine.sync(reviews, SyncTrigger.MANUAL)
        assertThat(initial.status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(initial.counts.created).isEqualTo(5)
        assertThat(f.reviewCount()).isEqualTo(5)

        val added = remote.generateReviews(f.externalAccountId, f.firstLocation, 2)
        val edited = remote.updateReviews(f.externalAccountId, f.firstLocation, 1).single()

        val incremental = engine.sync(reviews, SyncTrigger.MANUAL)
        assertThat(incremental.status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(incremental.counts.created).isEqualTo(2)
        // Only what changed since the watermark is fetched (plus the record at the watermark itself).
        assertThat(incremental.counts.fetched).isBetween(3, 4)
        assertThat(f.reviewCount()).isEqualTo(7).isEqualTo(f.distinctReviewIds())
        assertThat(jdbc.queryForObject("SELECT comment FROM reviews WHERE external_review_id = ?", String::class.java, edited))
            .endsWith("(edited 1)")
        assertThat(jdbc.queryForList("SELECT external_review_id FROM reviews WHERE external_review_id IN (?, ?)", String::class.java, *added.toTypedArray()))
            .hasSize(2)

        val again = engine.sync(reviews, SyncTrigger.MANUAL)
        assertThat(again.status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(again.counts.created).isZero()
        assertThat(f.reviewCount()).isEqualTo(7)

        val runs = jdbc.queryForObject(
            "SELECT count(*) FROM sync_runs WHERE polling_configuration_id = ? AND status = 'SUCCEEDED' AND finished_at IS NOT NULL",
            Int::class.java, reviews,
        )
        assertThat(runs).isEqualTo(3)
        assertThat(config(reviews)["last_success_at"]).isNotNull()
        assertThat(config(reviews)["consecutive_failures"]).isEqualTo(0)
        assertThat(config(reviews)["lease_owner"]).isNull()
    }

    @Test
    fun `owner replies are stored as interactions linked to their review`() {
        val f = Fixture()
        engine.sync(f.discover(), SyncTrigger.MANUAL)

        val interactions = engine.sync(f.configFor("INTERACTIONS"), SyncTrigger.MANUAL)
        assertThat(interactions.status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(interactions.counts.created).isPositive()
        assertThat(
            jdbc.queryForObject(
                """
                SELECT count(*) FROM interactions i JOIN business_locations l ON l.id = i.location_id
                WHERE l.connected_account_id = ? AND i.interaction_type = 'OWNER_REPLY' AND i.review_id IS NULL
                """.trimIndent(),
                Int::class.java, f.accountId,
            ),
        ).isZero()
    }

    @Test
    fun `an interaction stored before its review is linked when the review arrives`() {
        val f = Fixture()
        f.discover()
        fun unlinked() = jdbc.queryForObject(
            """
            SELECT count(*) FROM interactions i JOIN business_locations l ON l.id = i.location_id
            WHERE l.connected_account_id = ? AND i.review_id IS NULL
            """.trimIndent(),
            Int::class.java, f.accountId,
        )!!

        // Interactions first: their reviews are not stored yet, so they wait with the provider's review ID.
        val interactions = engine.sync(f.configFor("INTERACTIONS"), SyncTrigger.MANUAL)
        assertThat(interactions.counts.created).isPositive()
        assertThat(unlinked()).isEqualTo(interactions.counts.created)
        assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM interactions i JOIN business_locations l ON l.id = i.location_id WHERE l.connected_account_id = ? AND i.external_review_id IS NULL",
                Int::class.java, f.accountId,
            ),
        ).isZero()

        // The review sync links them, without refetching the interactions.
        engine.sync(f.configFor("REVIEWS"), SyncTrigger.MANUAL)
        assertThat(unlinked()).isZero()
    }

    @Test
    fun `a polling tick syncs reviews before their interactions, so replies are linked`() {
        val f = Fixture()
        jdbc.update("UPDATE polling_configurations SET next_run_at = now() - interval '1 minute' WHERE id = ?", f.locationsConfig)
        polling.runDue() // discovers locations; their new configurations are due at once
        jdbc.update(
            "UPDATE polling_configurations SET next_run_at = now() - interval '1 minute' WHERE connected_account_id = ? AND location_id IS NOT NULL",
            f.accountId,
        )
        polling.runDue()

        val (total, unlinked) = jdbc.queryForObject(
            """
            SELECT count(*), count(*) FILTER (WHERE i.review_id IS NULL) FROM interactions i
            JOIN business_locations l ON l.id = i.location_id WHERE l.connected_account_id = ?
            """.trimIndent(),
            { rs, _ -> rs.getInt(1) to rs.getInt(2) }, f.accountId,
        )!!
        assertThat(total).isPositive()
        assertThat(unlinked).isZero()
    }

    @Test
    fun `a failure mid-way keeps the stored pages and the next run resumes from the saved page token`() {
        val f = Fixture()
        val reviews = f.discover()
        remote.failNext(Category.TRANSIENT, afterCalls = 1) // the second page fails

        val partial = engine.sync(reviews, SyncTrigger.MANUAL)
        assertThat(partial.status).isEqualTo(SyncResult.Status.PARTIAL)
        assertThat(f.reviewCount()).isEqualTo(2)
        assertThat(lastError(reviews)).containsEntry("error_code", "TRANSIENT").containsEntry("http_status", 503)
            .containsEntry("retryable", true).containsEntry("run_status", "PARTIAL")
        assertThat(jdbc.queryForObject("SELECT page_token FROM sync_cursors WHERE polling_configuration_id = ?", String::class.java, reviews))
            .isEqualTo("offset:2")
        assertThat(config(reviews)["consecutive_failures"]).isEqualTo(1)
        assertThat(config(reviews)["lease_owner"]).isNull()

        val resumed = engine.sync(reviews, SyncTrigger.MANUAL)
        assertThat(resumed.status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(resumed.counts.created).isEqualTo(3)
        assertThat(f.reviewCount()).isEqualTo(5).isEqualTo(f.distinctReviewIds())
        assertThat(config(reviews)["consecutive_failures"]).isEqualTo(0)
    }

    @Test
    fun `failures back off exponentially and a success resets the schedule`() {
        val f = Fixture()
        val reviews = f.discover() // interval 900 s (app.polling.default-interval)

        remote.failNext(Category.TRANSIENT)
        engine.sync(reviews, SyncTrigger.MANUAL)
        assertThat(nextRunInSeconds(reviews)).isCloseTo(1800.0 * 1.05, within(1800.0 * 0.06))

        remote.failNext(Category.TRANSIENT)
        engine.sync(reviews, SyncTrigger.MANUAL)
        assertThat(config(reviews)["consecutive_failures"]).isEqualTo(2)
        assertThat(nextRunInSeconds(reviews)).isCloseTo(3600.0 * 1.05, within(3600.0 * 0.06))

        assertThat(engine.sync(reviews, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(config(reviews)["consecutive_failures"]).isEqualTo(0)
        assertThat(nextRunInSeconds(reviews)).isCloseTo(900.0, within(5.0))
    }

    @Test
    fun `a rate limit waits for the provider's retry-after`() {
        val f = Fixture()
        val reviews = f.discover()
        remote.failNext(Category.RATE_LIMITED, retryAfter = Duration.ofSeconds(120))

        assertThat(engine.sync(reviews, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.FAILED)
        assertThat(lastError(reviews)).containsEntry("error_code", "RATE_LIMITED").containsEntry("http_status", 429)
        assertThat(nextRunInSeconds(reviews)).isCloseTo(120.0, within(5.0))
    }

    @Test
    fun `expired credentials mark the account for re-authorisation and stop its scheduled runs`() {
        val f = Fixture()
        val reviews = f.discover()
        remote.failNext(Category.AUTH_EXPIRED)

        assertThat(engine.sync(reviews, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.FAILED)
        assertThat(f.accountStatus()).isEqualTo("REAUTH_REQUIRED")
        assertThat(lastError(reviews)).containsEntry("error_code", "AUTH_EXPIRED").containsEntry("retryable", false)
        jdbc.update("UPDATE polling_configurations SET next_run_at = now() - interval '1 minute' WHERE connected_account_id = ?", f.accountId)
        assertThat(store.dueConfigurationIds(1000)).doesNotContain(reviews, f.locationsConfig)

        // The connection check at the start of the next run still fails, and says so.
        assertThat(engine.sync(reviews, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.FAILED)
        assertThat(lastError(reviews)).containsEntry("error_code", "AUTH_EXPIRED")

        remote.restoreAuth(f.externalAccountId)
        assertThat(engine.sync(reviews, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(f.accountStatus()).isEqualTo("ACTIVE")
        assertThat(jdbc.queryForObject("SELECT last_checked_at FROM connected_accounts WHERE id = ?", Instant::class.java, f.accountId))
            .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES))
    }

    @Test
    fun `a location removed at the provider is marked and no longer polled`() {
        val f = Fixture()
        val reviews = f.discover()
        remote.removeLocation(f.externalAccountId, f.firstLocation)

        assertThat(engine.sync(reviews, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.FAILED)
        assertThat(jdbc.queryForObject("SELECT l.status FROM business_locations l JOIN polling_configurations c ON c.location_id = l.id WHERE c.id = ?", String::class.java, reviews))
            .isEqualTo("REMOVED_AT_PROVIDER")
        jdbc.update("UPDATE polling_configurations SET next_run_at = now() - interval '1 minute' WHERE id = ?", reviews)
        assertThat(store.dueConfigurationIds(1000)).doesNotContain(reviews)
    }

    @Test
    fun `one connection never runs twice at once`() {
        val f = Fixture()
        val reviews = f.discover()
        val interactions = f.configFor("INTERACTIONS")

        assertThat(tx.execute { store.claim(reviews, "other-instance", 300, requireDue = false) }).isTrue()
        assertThat(engine.sync(reviews, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.ALREADY_RUNNING)
        // Another configuration of the same connected account is refused as well.
        assertThat(engine.sync(interactions, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.ALREADY_RUNNING)

        tx.executeWithoutResult { store.release(reviews, "other-instance") }
        assertThat(engine.sync(interactions, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)
    }

    @Test
    fun `concurrent claims on two configurations of one account never both succeed`() {
        val f = Fixture()
        val a = f.discover()
        val b = f.configFor("INTERACTIONS")
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(20) { round ->
                val start = CountDownLatch(1)
                val claims = listOf(a, b).map { id ->
                    pool.submit<Boolean> {
                        start.await()
                        tx.execute { store.claim(id, "worker-$round-$id", 300, requireDue = false) } == true
                    }
                }
                start.countDown()
                val won = claims.map { it.get(10, TimeUnit.SECONDS) }
                assertThat(won.count { it }).`as`("round $round").isEqualTo(1)
                tx.executeWithoutResult {
                    store.release(a, "worker-$round-$a")
                    store.release(b, "worker-$round-$b")
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a scheduled tick skips configurations that are no longer due`() {
        val f = Fixture()
        val reviews = f.discover()
        engine.sync(reviews, SyncTrigger.MANUAL) // next run in 15 minutes

        assertThat(engine.sync(reviews, SyncTrigger.SCHEDULED).status).isEqualTo(SyncResult.Status.ALREADY_RUNNING)
        assertThat(engine.sync(reviews, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)
    }

    @Test
    fun `one failing integration does not stop the others`() {
        val healthy = Fixture()
        val broken = Fixture()
        val good = healthy.discover()
        val bad = broken.discover()
        remote.removeLocation(broken.externalAccountId, broken.firstLocation)
        // An account whose provider is not active in this environment fails cleanly too.
        val noProvider = Fixture(provider = "GOOGLE_BUSINESS_PROFILE").locationsConfig
        jdbc.update("UPDATE polling_configurations SET next_run_at = now() - interval '1 minute' WHERE id IN (?, ?, ?)", good, bad, noProvider)

        polling.runDue()

        fun lastRun(id: UUID) = jdbc.queryForObject(
            "SELECT status FROM sync_runs WHERE polling_configuration_id = ? ORDER BY started_at DESC LIMIT 1", String::class.java, id,
        )
        assertThat(lastRun(good)).isEqualTo("SUCCEEDED")
        assertThat(lastRun(bad)).isEqualTo("FAILED")
        assertThat(lastRun(noProvider)).isEqualTo("FAILED")
        assertThat(lastError(noProvider)).containsEntry("error_code", "PERMANENT")
        // runDue also runs every other due configuration (e.g. the second location), so count this one only.
        assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM reviews r JOIN polling_configurations c ON c.location_id = r.location_id WHERE c.id = ?",
                Int::class.java, good,
            ),
        ).isEqualTo(5)
    }
}
