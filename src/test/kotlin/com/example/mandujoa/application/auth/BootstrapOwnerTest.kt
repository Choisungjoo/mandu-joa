package com.example.mandujoa.application.auth

import com.example.mandujoa.PostgresTestConfiguration
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.ContextConfiguration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder

/**
 * ADR 0009 architecture test 2: an empty database plus the variables gives one organization and one
 * owner; a second start creates nothing. The database is shared by all test classes, so it is emptied
 * before this test's application starts; the demo seeder is off, so nothing else writes to it.
 */
@SpringBootTest(
    properties = [
        "app.provider.mode=mock", "app.mock.seed=false", "app.polling.enabled=false",
        "BOOTSTRAP_ORGANIZATION_NAME=Mandu Café", "BOOTSTRAP_OWNER_EMAIL=owner@mandu.test",
        "BOOTSTRAP_OWNER_PASSWORD=bootstrap-password-1",
    ],
)
@Import(PostgresTestConfiguration::class)
@ContextConfiguration(initializers = [PostgresTestConfiguration.EmptyDatabase::class])
class BootstrapOwnerTest(
    @Autowired private val bootstrap: BootstrapOwner,
    @Autowired private val jdbc: JdbcTemplate,
    @Autowired private val encoder: PasswordEncoder,
) {
    @Test
    fun `the first start creates one organization and its owner, and a second start creates nothing`() {
        // The application start already ran it.
        assertThat(count("organizations")).isEqualTo(1)
        assertThat(count("app_users")).isEqualTo(1)
        val owner = jdbc.queryForMap(
            """
            SELECT u.email, u.password_hash, m.role, o.name, o.slug FROM app_users u
            JOIN organization_memberships m ON m.user_id = u.id JOIN organizations o ON o.id = m.organization_id
            """.trimIndent(),
        )
        assertThat(owner).containsEntry("email", "owner@mandu.test").containsEntry("role", "OWNER")
            .containsEntry("name", "Mandu Café").containsEntry("slug", "mandu-caf")
        val hash = owner["password_hash"] as String
        assertThat(hash).startsWith("{bcrypt}").doesNotContain("bootstrap-password-1")
        assertThat(encoder.matches("bootstrap-password-1", hash)).isTrue()
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM audit_events WHERE action = 'auth.bootstrap_owner_created' AND actor_type = 'SYSTEM'", Long::class.java,
        )).isEqualTo(1)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE changes::text LIKE '%bootstrap-password-1%'", Long::class.java))
            .isZero()

        assertThat(bootstrap.run()).isEqualTo(BootstrapOwner.Result.USERS_EXIST)
        assertThat(count("organizations")).isEqualTo(1)
        assertThat(count("app_users")).isEqualTo(1)
    }

    private fun count(table: String) = jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)!!
}
