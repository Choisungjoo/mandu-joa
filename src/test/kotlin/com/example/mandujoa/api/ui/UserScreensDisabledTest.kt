package com.example.mandujoa.api.ui

import com.example.mandujoa.PostgresTestConfiguration
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.net.URI
import java.util.UUID

/**
 * Without a login, the user screens and their APIs follow `app.ui.enabled`: off means gone
 * (ADR 0005, ADR 0006 sections 4 and 7). The operator status screen has its own switch.
 */
@SpringBootTest(properties = ["app.ui.enabled=false", "app.polling.enabled=false"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class)
class UserScreensDisabledTest(@Autowired private val mvc: MockMvc) {

    @Test
    fun `the user screens do not exist when they are off, page files included`() {
        for (path in listOf("/app", "/app/", "/app/connections", "/app/replies", "/app/index.html")) {
            mvc.get(path).andExpect { status { isNotFound() } }
        }
        // Spellings the static file handler would still resolve to /app/index.html.
        for (raw in listOf("/%61pp/index.html", "/app;x=1/index.html", "//app/index.html")) {
            mvc.get(URI(raw)).andExpect { status { isNotFound() } }
        }
    }

    @Test
    fun `the sync API does not exist when the user screens are off`() {
        mvc.get("/api/sync/connections").andExpect { status { isNotFound() } }
        mvc.post("/api/sync/configurations/${UUID.randomUUID()}").andExpect { status { isNotFound() } }
    }

    @Test
    fun `the OAuth endpoints do not exist when the user screens are off (ADR 0006, section 4)`() {
        mvc.get("/api/oauth/google/start").andExpect { status { isNotFound() } }
        mvc.get("/api/oauth/google/callback").andExpect { status { isNotFound() } }
        mvc.post("/api/oauth/accounts/${UUID.randomUUID()}/disconnect").andExpect { status { isNotFound() } }
    }

    @Test
    fun `the replies API does not exist when the user screens are off (ADR 0006, section 7)`() {
        mvc.get("/api/replies").andExpect { status { isNotFound() } }
        mvc.post("/api/replies/drafts/${UUID.randomUUID()}/publish").andExpect { status { isNotFound() } }
        mvc.post("/api/replies/reviews/${UUID.randomUUID()}/delete-reply").andExpect { status { isNotFound() } }
    }

    @Test
    fun `the home page and the navigation menu offer only the status screen`() {
        mvc.get("/").andExpect {
            status { isOk() }
            content { string(containsString("href=\"/status/\"")) }
            content { string(not(containsString("href=\"/app/\""))) }
        }
        mvc.get("/api/screens").andExpect {
            status { isOk() }
            jsonPath("$.screens[*].id") { value(contains("status")) }
        }
    }

    @Test
    fun `the operator status screen keeps its own switch`() {
        mvc.get("/status").andExpect { forwardedUrl("/status/index.html") }
        mvc.get("/status/index.html").andExpect { status { isOk() } }
        mvc.get("/api/status/database").andExpect { status { isOk() } }
    }
}
