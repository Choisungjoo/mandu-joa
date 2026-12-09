package com.example.mandujoa.application.retention

import com.example.mandujoa.PostgresTestConfiguration
import com.example.mandujoa.persistence.integration.BusinessLocation
import com.example.mandujoa.persistence.integration.BusinessLocationRepository
import com.example.mandujoa.persistence.integration.ConnectedAccount
import com.example.mandujoa.persistence.integration.ConnectedAccountRepository
import com.example.mandujoa.persistence.integration.IntegrationProvider
import com.example.mandujoa.persistence.organization.Organization
import com.example.mandujoa.persistence.organization.OrganizationRepository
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
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/**
 * ADR 0004: every retention run leaves a SYSTEM audit event, and the status screen reads the
 * outcome from the database instead of memory.
 */
@SpringBootTest(properties = ["app.retention.enabled=true"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class)
class RetentionOutcomeTest(
    @Autowired private val retention: RetentionService,
    @Autowired private val organizations: OrganizationRepository,
    @Autowired private val accounts: ConnectedAccountRepository,
    @Autowired private val locations: BusinessLocationRepository,
    @Autowired private val jdbc: JdbcTemplate,
    @Autowired private val dataSource: DataSource,
    @Autowired private val mvc: MockMvc,
) {

    private data class Event(val action: String, val actorType: String, val changes: String?)

    private fun latestRetentionEvent(): Event = jdbc.query(
        """
        SELECT action, actor_type, changes::text FROM audit_events
        WHERE action LIKE 'retention.%' ORDER BY occurred_at DESC LIMIT 1
        """.trimIndent(),
    ) { rs, _ -> Event(rs.getString(1), rs.getString(2), rs.getString(3)) }.single()

    @Test
    fun `a completed run is recorded with its counts and shown on the status screen`() {
        val report = retention.run()

        assertThat(report.ran()).isTrue()
        val event = latestRetentionEvent()
        assertThat(event.action).isEqualTo(RetentionService.COMPLETED)
        assertThat(event.actorType).isEqualTo("SYSTEM")
        assertThat(event.changes).contains("\"reviews\"", "\"auditEvents\"")

        mvc.get("/api/status/database").andExpect {
            status { isOk() }
            jsonPath("$.retention.lastRunResult") { value("completed") }
            jsonPath("$.retention.lastRunCounts.reviews") { isNumber() }
            jsonPath("$.retention.lastRunError") { doesNotExist() }
            jsonPath("$.recentActivity[0].action") { value(RetentionService.COMPLETED) }
            jsonPath("$.recentActivity[0].actorLabel") { value("system") }
        }
    }

    /** A Google location whose figures (ADR 0008) arrived [daysAgo] days ago. */
    private fun ratedLocation(daysAgo: Long, disconnectedDaysAgo: Long? = null): UUID {
        val slug = "ret-${UUID.randomUUID()}"
        val org = organizations.save(Organization("Org $slug", slug))
        val account = accounts.save(ConnectedAccount(org, IntegrationProvider.GOOGLE_BUSINESS_PROFILE, "accounts/$slug").apply {
            disconnectedDaysAgo?.let { disconnect(Instant.now().minus(Duration.ofDays(it))) }
        })
        val location = locations.save(BusinessLocation(org, account, "locations/$slug"))
        jdbc.update(
            """
            UPDATE business_locations SET average_rating = 4.30, total_review_count = 128,
                review_summary_fetched_at = now() - make_interval(days => ?) WHERE id = ?
            """.trimIndent(),
            daysAgo.toInt(), location.id,
        )
        return location.id
    }

    private fun figures(locationId: UUID): Map<String, Any?> = jdbc.queryForMap(
        "SELECT average_rating, total_review_count, review_summary_fetched_at FROM business_locations WHERE id = ?", locationId,
    )

    @Test
    fun `a location's average and count from Google are cleared after 30 days and counted`() {
        val stale = ratedLocation(daysAgo = 31)
        val fresh = ratedLocation(daysAgo = 29)
        val disconnected = ratedLocation(daysAgo = 1, disconnectedDaysAgo = 1)

        val report = retention.run()

        assertThat(figures(stale).values).containsOnlyNulls()
        assertThat(figures(disconnected).values).containsOnlyNulls()
        figures(fresh).let {
            assertThat(it["average_rating"]).isEqualTo(BigDecimal("4.30"))
            assertThat(it["total_review_count"]).isEqualTo(128)
        }
        assertThat(report.ratingSummaries()).isGreaterThanOrEqualTo(2)
        assertThat(latestRetentionEvent().changes).contains("\"ratingSummaries\"")
    }

    @Test
    fun `a failed run is recorded, warns on the status screen, and clears after a good run`() {
        retention.recordFailure(IllegalStateException("disk full"))

        assertThat(latestRetentionEvent().action).isEqualTo(RetentionService.FAILED)
        mvc.get("/api/status/database").andExpect {
            jsonPath("$.health") { value("WARNING") }
            jsonPath("$.warnings") { value(hasItem("Last retention run failed: disk full")) }
            jsonPath("$.retention.lastRunResult") { value("failed") }
            jsonPath("$.retention.lastRunError") { value("disk full") }
        }

        retention.run()
        mvc.get("/api/status/database").andExpect {
            jsonPath("$.retention.lastRunResult") { value("completed") }
            jsonPath("$.retention.lastRunError") { doesNotExist() }
        }
    }

    @Test
    fun `a run skipped because another instance holds the lock is recorded`() {
        dataSource.connection.use { other ->
            other.createStatement().use { it.execute("SELECT pg_advisory_lock(${RetentionService.LOCK_KEY})") }
            try {
                val report = retention.run()
                assertThat(report.ran()).isFalse()
            } finally {
                other.createStatement().use { it.execute("SELECT pg_advisory_unlock(${RetentionService.LOCK_KEY})") }
            }
        }

        assertThat(latestRetentionEvent().action).isEqualTo(RetentionService.SKIPPED)
        mvc.get("/api/status/database").andExpect {
            jsonPath("$.retention.lastRunResult") { value("skipped") }
            jsonPath("$.retention.lastRunError") { doesNotExist() }
        }
    }
}
