package com.example.mandujoa.api.auth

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
import com.example.mandujoa.provider.mock.MockProvider
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.web.csrf.CookieCsrfTokenRepository
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import java.util.UUID

/**
 * ADR 0009's architecture tests, plus the Stage 1 tests of sign-in, sign-out and password change.
 * Run against PostgreSQL. Requests here are signed out unless they sign in through the API.
 */
@SpringBootTest(properties = ["app.provider.mode=mock", "app.polling.enabled=false"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class)
class LoginArchitectureTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val jdbc: JdbcTemplate,
    @Autowired private val encoder: PasswordEncoder,
    @Autowired private val engine: SyncEngine,
    @Autowired private val organizations: OrganizationRepository,
    @Autowired private val accounts: ConnectedAccountRepository,
    @Autowired private val configurations: PollingConfigurationRepository,
    @Autowired @Qualifier("requestMappingHandlerMapping") private val mappings: RequestMappingHandlerMapping,
    @Autowired private val csrfTokens: CookieCsrfTokenRepository,
) {
    private val mapper = ObjectMapper()

    private fun organization(): UUID = organizations.save(Organization("Org", "org-${UUID.randomUUID()}")).id

    /** A user who can sign in with [password]; returns the email. */
    private fun user(password: String = PASSWORD, role: String = "OWNER", organizationId: UUID = organization()): String {
        val email = "user-${UUID.randomUUID()}@example.test"
        val id = SignedInTestConfiguration.user(jdbc, organizationId, email, role)
        jdbc.update("UPDATE app_users SET password_hash = ? WHERE id = ?", encoder.encode(password), id)
        return email
    }

    private fun userId(email: String): UUID = jdbc.queryForObject("SELECT id FROM app_users WHERE email = ?", UUID::class.java, email)!!

    private fun login(email: String, password: String, ip: String = "198.51.100.${(1..250).random()}") =
        mvc.post("/api/auth/login") {
            with(csrf())
            header("X-Real-IP", ip)
            contentType = MediaType.APPLICATION_JSON
            content = mapper.writeValueAsString(mapOf("email" to email, "password" to password))
        }

    private fun session(email: String, password: String = PASSWORD): MockHttpSession =
        login(email, password).andExpect { status { isOk() } }.andReturn().request.getSession(false) as MockHttpSession

    private fun audits(action: String, email: String): List<Map<String, Any?>> = jdbc.queryForList(
        "SELECT actor_user_id, actor_label, changes::text AS changes FROM audit_events WHERE action = ? AND actor_label = ?",
        action, email,
    )

    // --- Architecture test 1: closed by default -------------------------------------------------

    @Test
    fun `every API endpoint but the open ones answers 401 without a session`() {
        val open = setOf("/api/auth/login", "/api/oauth/google/callback")
        val checked = mutableListOf<String>()
        mappings.handlerMethods.keys.forEach { info ->
            val methods = info.methodsCondition.methods.map { HttpMethod.valueOf(it.name) }.ifEmpty { listOf(HttpMethod.GET) }
            info.patternValues.filter { it.startsWith("/api/") && it !in open && !it.startsWith("/api/status/") }.forEach { pattern ->
                val path = pattern.replace(Regex("\\{[^}]+}"), UUID.randomUUID().toString())
                methods.forEach { method ->
                    val result = mvc.perform(MockMvcRequestBuilders.request(method, path).with(csrf())).andReturn()
                    assertThat(result.response.status).describedAs("$method $pattern").isEqualTo(401)
                    checked += "$method $pattern"
                }
            }
        }
        assertThat(checked).contains("GET /api/replies", "GET /api/sync/connections", "POST /api/auth/password", "GET /api/auth/me")
    }

    @Test
    fun `a change without the CSRF token answers 403, signed in or not`() {
        val session = session(user())
        mvc.post("/api/auth/logout") { this.session = session }.andExpect { status { isForbidden() } }
        mvc.post("/api/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"a@b.c","password":"x"}"""
        }.andExpect { status { isForbidden() } }
        // Still signed in: the refused request changed nothing.
        mvc.get("/api/auth/me") { this.session = session }.andExpect { status { isOk() } }
    }

    @Test
    fun `the app gets its CSRF token as a readable SameSite cookie`() {
        // On the repository itself: spring-security-test's csrf() swaps in a stub that writes no cookie.
        val request = MockHttpServletRequest()
        val response = MockHttpServletResponse()
        csrfTokens.saveToken(csrfTokens.generateToken(request), request, response)
        val cookie = response.getCookie("XSRF-TOKEN")!!
        assertThat(cookie.isHttpOnly).isFalse()
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Lax")
        assertThat(cookie.secure).isFalse() // dev; Secure everywhere else
    }

    // --- Sign-in, sign-out --------------------------------------------------------------------

    @Test
    fun `sign-in succeeds with the right password and is audited without it`() {
        val email = user()
        login(email, PASSWORD).andExpect {
            status { isOk() }
            jsonPath("$.email") { value(email) }
            jsonPath("$.role") { value("OWNER") }
            jsonPath("$.canPublish") { value(true) }
        }
        val events = audits("auth.login_succeeded", email)
        assertThat(events).hasSize(1)
        assertThat(events.single()["actor_user_id"]).isEqualTo(userId(email))
        assertThat(jdbc.queryForObject("SELECT last_login_at IS NOT NULL FROM app_users WHERE email = ?", Boolean::class.java, email)).isTrue()
    }

    @Test
    fun `a wrong password or an unknown email gets the same 401, audited with the email typed and never the password`() {
        val email = user()
        val wrong = "wrong-password-${UUID.randomUUID()}"
        val body = login(email, wrong).andExpect { status { isUnauthorized() } }.andReturn().response.contentAsString
        val unknown = "nobody-${UUID.randomUUID()}@example.test"
        val unknownBody = login(unknown, wrong).andExpect { status { isUnauthorized() } }.andReturn().response.contentAsString
        assertThat(body).isEqualTo(unknownBody)

        val failed = audits("auth.login_failed", email)
        assertThat(failed).hasSize(1)
        assertThat(failed.single()["changes"] as String).contains(email).doesNotContain(wrong)
        assertThat(audits("auth.login_failed", unknown).single()["changes"] as String).doesNotContain(wrong)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE changes::text LIKE ?", Long::class.java, "%$wrong%")).isZero()
    }

    @Test
    fun `sign-out ends the session and is audited`() {
        val email = user()
        val session = session(email)
        mvc.get("/api/auth/me") { this.session = session }.andExpect { status { isOk() } }
        mvc.post("/api/auth/logout") { this.session = session; with(csrf()) }.andExpect { status { isNoContent() } }
        mvc.get("/api/auth/me") { this.session = session }.andExpect { status { isUnauthorized() } }
        assertThat(audits("auth.logout", email)).hasSize(1)
    }

    @Test
    fun `a disabled user's session ends at the next request`() {
        val email = user()
        val session = session(email)
        jdbc.update("UPDATE app_users SET status = 'DISABLED' WHERE email = ?", email)
        mvc.get("/api/auth/me") { this.session = session }.andExpect { status { isUnauthorized() } }
        login(email, PASSWORD).andExpect { status { isUnauthorized() } }
    }

    // --- Architecture test 3: throttling -----------------------------------------------------

    @Test
    fun `the sixth failed sign-in for one email is refused even with the right password, and audited`() {
        val email = user()
        repeat(5) { login(email, "wrong-password-$it").andExpect { status { isUnauthorized() } } }
        login(email, PASSWORD).andExpect {
            status { isUnauthorized() }
            jsonPath("$.message") { value(AuthController.LOCKED_MESSAGE) }
        }
        assertThat(audits("auth.login_locked", email)).hasSize(1)
        assertThat(audits("auth.login_succeeded", email)).isEmpty()
    }

    @Test
    fun `twenty failed sign-ins from one address lock that address`() {
        val ip = "203.0.113.${(1..250).random()}"
        repeat(20) { login("someone-$it-${UUID.randomUUID()}@example.test", "wrong-password", ip).andExpect { status { isUnauthorized() } } }
        val email = user()
        login(email, PASSWORD, ip).andExpect { jsonPath("$.message") { value(AuthController.LOCKED_MESSAGE) } }
        // Another address is not locked.
        login(email, PASSWORD, "192.0.2.${(1..250).random()}").andExpect { status { isOk() } }
    }

    @Test
    fun `a successful sign-in resets the email's count`() {
        val email = user()
        repeat(4) { login(email, "wrong-password-$it").andExpect { status { isUnauthorized() } } }
        login(email, PASSWORD).andExpect { status { isOk() } }
        repeat(4) { login(email, "wrong-password-$it").andExpect { status { isUnauthorized() } } }
        login(email, PASSWORD).andExpect { status { isOk() } }
    }

    // --- Password change ----------------------------------------------------------------------

    private fun changePassword(session: MockHttpSession, current: String, new: String) = mvc.post("/api/auth/password") {
        this.session = session
        with(csrf())
        contentType = MediaType.APPLICATION_JSON
        content = mapper.writeValueAsString(mapOf("currentPassword" to current, "newPassword" to new))
    }

    @Test
    fun `a password change ends the user's other sessions and keeps this one`() {
        val email = user()
        val here = session(email)
        val elsewhere = session(email)
        val newPassword = "a-new-password-${UUID.randomUUID()}"
        changePassword(here, PASSWORD, newPassword).andExpect { status { isNoContent() } }

        mvc.get("/api/auth/me") { session = here }.andExpect { status { isOk() } }
        mvc.get("/api/auth/me") { session = elsewhere }.andExpect { status { isUnauthorized() } }
        login(email, PASSWORD).andExpect { status { isUnauthorized() } }
        login(email, newPassword).andExpect { status { isOk() } }
        val event = audits("auth.password_changed", email).single()
        assertThat(event["changes"] as String).doesNotContain(newPassword).doesNotContain(PASSWORD)
    }

    @Test
    fun `a password change needs the current password and at least 12 characters`() {
        val email = user()
        val session = session(email)
        changePassword(session, "not-the-password", "long-enough-password").andExpect { status { isBadRequest() } }
        changePassword(session, PASSWORD, "too-short").andExpect {
            status { isBadRequest() }
            jsonPath("$.message") { value("Use at least 12 characters") }
        }
        login(email, PASSWORD).andExpect { status { isOk() } }
    }

    // --- Architecture tests 4 and 5: the actor, and the viewer --------------------------------

    /** A synced mock account in [organizationId]; returns the ID of its first review. */
    private fun review(organizationId: UUID): UUID {
        val external = "acc-${UUID.randomUUID()}"
        val account = accounts.save(ConnectedAccount(organizations.getReferenceById(organizationId), MockProvider.CODE, external))
        engine.sync(configurations.save(PollingConfiguration.forAccount(account)).id, SyncTrigger.MANUAL)
        jdbc.queryForList(
            "SELECT id FROM polling_configurations WHERE connected_account_id = ? AND resource_type = 'REVIEWS'",
            UUID::class.java, account.id,
        ).forEach { engine.sync(it, SyncTrigger.MANUAL) }
        return jdbc.queryForObject("SELECT id FROM reviews WHERE external_review_id = ?", UUID::class.java, "$external-loc-1-rev-1")!!
    }

    private fun publish(session: MockHttpSession, review: UUID, text: String) = mvc.post("/api/replies/reviews/$review/publish") {
        this.session = session
        with(csrf())
        contentType = MediaType.APPLICATION_JSON
        content = mapper.writeValueAsString(mapOf("text" to text))
    }

    @Test
    fun `a publish records the signed-in user as approver and in the audit event`() {
        val organizationId = organization()
        val review = review(organizationId)
        val email = user(organizationId = organizationId)
        publish(session(email), review, "Thank you for visiting!").andExpect { status { isOk() } }

        val owner = userId(email)
        assertThat(jdbc.queryForObject("SELECT approved_by_user_id FROM response_drafts WHERE review_id = ?", UUID::class.java, review))
            .isEqualTo(owner)
        val approved = jdbc.queryForMap(
            "SELECT actor_type, actor_user_id, actor_label FROM audit_events WHERE action = 'reply.approved' AND changes->>'reviewId' = ?",
            review.toString(),
        )
        assertThat(approved).containsEntry("actor_type", "USER").containsEntry("actor_user_id", owner).containsEntry("actor_label", email)
    }

    @Test
    fun `a viewer's publish is refused and nothing is stored`() {
        val organizationId = organization()
        val review = review(organizationId)
        val email = user(role = "VIEWER", organizationId = organizationId)
        val session = session(email)
        login(email, PASSWORD).andExpect { jsonPath("$.canPublish") { value(false) } }

        publish(session, review, "Thank you!").andExpect {
            status { isForbidden() }
            jsonPath("$.message") { value("Viewers can't publish replies") }
        }
        mvc.post("/api/replies/reviews/$review/delete-reply") { this.session = session; with(csrf()) }.andExpect { status { isForbidden() } }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM response_drafts WHERE review_id = ?", Long::class.java, review)).isZero()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM response_publications WHERE review_id = ?", Long::class.java, review)).isZero()
        // The screen says why the button is off.
        mvc.get("/api/replies") { this.session = session }.andExpect {
            status { isOk() }
            jsonPath("$.reviews[0].publishBlockedReason") { value("Viewers can't publish replies") }
        }
        assertThat(audits("reply.publish_requested", email).single()["changes"] as String).contains("refused")
    }

    companion object {
        const val PASSWORD = "correct-horse-battery"
    }
}
