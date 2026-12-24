package com.example.mandujoa.api.ui

import com.example.mandujoa.PostgresTestConfiguration
import com.example.mandujoa.SignedInTestConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.util.UUID

/**
 * ADR 0010 architecture test 1: every page address and a deep link return the app, built files are
 * served as files, and Ticket 4's addresses still lead into the app (whose router moves /app/replies
 * on to the Inbox).
 */
@SpringBootTest(properties = ["app.ui.enabled=true", "app.polling.enabled=false"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class, SignedInTestConfiguration::class)
class AppRoutesArchitectureTest(@Autowired private val mvc: MockMvc) {

    @Test
    fun `every page address, a deep link and an unknown page load the app`() {
        val pages = listOf(
            "/app", "/app/", "/app/login", "/app/inbox", "/app/inbox/${UUID.randomUUID()}", "/app/analytics",
            "/app/locations", "/app/connections", "/app/activity", "/app/settings", "/app/no-such-page",
            // Ticket 4's addresses.
            UserScreensController.CONNECTIONS, UserScreensController.REPLIES,
        )
        for (path in pages) mvc.get(path).andExpect { forwardedUrl("/app/index.html") }
    }

    @Test
    fun `built files are served as files, and a missing one is not turned into the app`() {
        mvc.get("/app/index.html").andExpect {
            status { isOk() }
            forwardedUrl(null)
        }
        mvc.get("/app/missing.js").andExpect { status { isNotFound() } }
    }

    @Test
    fun `the menu status comes from the server`() {
        mvc.get("/api/app/nav").andExpect {
            status { isOk() }
            jsonPath("$.connections.count") { isNumber() }
            // Stored reviews are not counted (ADR 0012 section 5): the Inbox only has a dot.
            jsonPath("$.inbox") { exists() }
            jsonPath("$.inbox.count") { doesNotExist() }
        }
    }
}
