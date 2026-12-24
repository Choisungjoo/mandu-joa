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

/** The user screens work on their own, with the operator status screen switched off. */
@SpringBootTest(properties = ["app.status.enabled=false", "app.ui.enabled=true", "app.polling.enabled=false"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class, SignedInTestConfiguration::class)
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
    fun `the bare address leads to the app`() {
        mvc.get("/").andExpect {
            status { isFound() }
            header { string("Location", "/app/") }
            // Never kept by the browser, so the address can lead elsewhere later.
            header { string("Cache-Control", "no-store") }
        }
    }
}
