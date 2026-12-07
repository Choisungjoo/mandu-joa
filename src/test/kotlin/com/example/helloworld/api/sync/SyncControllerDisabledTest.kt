package com.example.helloworld.api.sync

import com.example.helloworld.PostgresTestConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.util.UUID

/** Without a login, the sync API follows the status screen switch: off means gone (ADR 0005). */
@SpringBootTest(properties = ["app.status.enabled=false", "app.polling.enabled=false"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class)
class SyncControllerDisabledTest(@Autowired private val mvc: MockMvc) {

    @Test
    fun `the sync API does not exist when the status screen is off`() {
        mvc.get("/api/sync/connections").andExpect { status { isNotFound() } }
        mvc.post("/api/sync/configurations/${UUID.randomUUID()}").andExpect { status { isNotFound() } }
    }

    @Test
    fun `the OAuth endpoints do not exist when the status screen is off (ADR 0006, section 4)`() {
        mvc.get("/api/oauth/google/start").andExpect { status { isNotFound() } }
        mvc.get("/api/oauth/google/callback").andExpect { status { isNotFound() } }
        mvc.post("/api/oauth/accounts/${UUID.randomUUID()}/disconnect").andExpect { status { isNotFound() } }
    }

    @Test
    fun `the replies API does not exist when the status screen is off (ADR 0006, section 7)`() {
        mvc.get("/api/replies").andExpect { status { isNotFound() } }
        mvc.post("/api/replies/drafts/${UUID.randomUUID()}/publish").andExpect { status { isNotFound() } }
        mvc.post("/api/replies/reviews/${UUID.randomUUID()}/delete-reply").andExpect { status { isNotFound() } }
    }
}
