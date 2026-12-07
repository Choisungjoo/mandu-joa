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

/** The user screens work on their own, with the operator status screen switched off. */
@SpringBootTest(properties = ["app.status.enabled=false", "app.ui.enabled=true", "app.polling.enabled=false"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class)
class UserScreensTest(@Autowired private val mvc: MockMvc) {

    @Test
    fun `every screen address loads the user app`() {
        for (path in listOf("/app", "/app/", UserScreensController.CONNECTIONS, UserScreensController.REPLIES)) {
            mvc.get(path).andExpect { forwardedUrl("/app/index.html") }
        }
        mvc.get("/app/index.html").andExpect { status { isOk() } }
    }

    @Test
    fun `the screens' APIs answer while the status screen is off`() {
        mvc.get("/api/sync/connections").andExpect { status { isOk() } }
        mvc.get("/api/replies").andExpect { status { isOk() } }
        mvc.get("/status").andExpect { status { isNotFound() } }
        mvc.get("/status/index.html").andExpect { status { isNotFound() } }
        mvc.get("/api/status/database").andExpect { status { isNotFound() } }
    }

    @Test
    fun `the home page carries the product name and links only the screens that are on`() {
        mvc.get("/").andExpect {
            status { isOk() }
            content { string(containsString("<h1>Mandujoa</h1>")) }
            content { string(containsString("href=\"/app/\"")) }
            content { string(not(containsString("href=\"/status/\""))) }
        }
    }

    @Test
    fun `the navigation menu lists only the screens that are on`() {
        mvc.get("/api/screens").andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
            jsonPath("$.screens[*].id") { value(contains("app")) }
            jsonPath("$.screens[0].path") { value("/app/") }
        }
    }
}
