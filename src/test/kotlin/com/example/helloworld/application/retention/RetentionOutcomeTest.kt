package com.example.helloworld.application.retention

import com.example.helloworld.PostgresTestConfiguration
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
