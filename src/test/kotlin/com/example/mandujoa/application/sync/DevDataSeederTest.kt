package com.example.mandujoa.application.sync

import com.example.mandujoa.PostgresTestConfiguration
import com.example.mandujoa.provider.mock.MockProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.ContextConfiguration
import org.springframework.jdbc.core.JdbcTemplate

/**
 * The dev profile runs the mock provider and seeds demo data at startup. The database is shared by all
 * test classes (other tests create the demo organization too), so it is emptied before this test's
 * application starts: what the assertions find is what the startup seeded.
 */
@SpringBootTest(properties = ["app.provider.mode=mock", "app.mock.seed=true"])
@Import(PostgresTestConfiguration::class)
@ContextConfiguration(initializers = [PostgresTestConfiguration.EmptyDatabase::class])
class DevDataSeederTest(
    @Autowired private val seeder: DevDataSeeder,
    @Autowired private val registry: ProviderRegistry,
    @Autowired private val jdbc: JdbcTemplate,
) {

    private fun count(sql: String) = jdbc.queryForObject(sql, Int::class.java)!!

    @Test
    fun `startup seeds one demo organization, mock account and locations configuration`() {
        // The registry's startup check passed, so V6 added the MOCK row.
        // The seeder only creates mock data; dev also registers the Google adapter (ADR 0006).
        assertThat(registry.codes).contains(MockProvider.CODE)

        assertThat(count("SELECT count(*) FROM organizations WHERE slug = 'demo'")).isEqualTo(1)
        assertThat(
            count(
                """
                SELECT count(*) FROM connected_accounts a JOIN organizations o ON o.id = a.organization_id
                WHERE o.slug = 'demo' AND a.provider_code = 'MOCK' AND a.external_account_id = 'mock-account-1'
                  AND a.status = 'ACTIVE'
                """.trimIndent(),
            ),
        ).isEqualTo(1)
        assertThat(
            count(
                """
                SELECT count(*) FROM polling_configurations c JOIN connected_accounts a ON a.id = c.connected_account_id
                WHERE a.external_account_id = 'mock-account-1' AND c.resource_type = 'LOCATIONS' AND c.enabled
                """.trimIndent(),
            ),
        ).isEqualTo(1)
        assertThat(count("SELECT count(*) FROM audit_events WHERE action = 'demo.seeded' AND actor_type = 'SYSTEM'"))
            .isEqualTo(1)
    }

    @Test
    fun `seeding again changes nothing`() {
        seeder.seed()
        seeder.seed()

        assertThat(count("SELECT count(*) FROM organizations WHERE slug = 'demo'")).isEqualTo(1)
        assertThat(count("SELECT count(*) FROM connected_accounts WHERE external_account_id = 'mock-account-1'")).isEqualTo(1)
        assertThat(count("SELECT count(*) FROM audit_events WHERE action = 'demo.seeded'")).isEqualTo(1)
    }

    @Test
    fun `the mock provider row has no age-based purge`() {
        val row = jdbc.queryForMap("SELECT content_retention_days, disconnected_purge_days FROM integration_providers WHERE code = 'MOCK'")
        assertThat(row["content_retention_days"]).isNull()
        assertThat(row["disconnected_purge_days"]).isEqualTo(0)
    }
}
