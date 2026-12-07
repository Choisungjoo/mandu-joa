package com.example.helloworld.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.support.PropertiesLoaderUtils
import java.util.Properties

/** The per-profile settings from ADR 0002, section 2, read straight from the properties files. */
class ProfilePropertiesTest {

    private fun load(name: String): Properties = PropertiesLoaderUtils.loadProperties(ClassPathResource(name))

    @Test
    fun `shared file defaults to dev and holds no per-profile values`() {
        val shared = load("application.properties")
        assertThat(shared.getProperty("spring.profiles.default")).isEqualTo("dev")
        assertThat(shared.stringPropertyNames()).doesNotContain(
            "spring.datasource.password", "app.status.enabled", "app.ui.enabled", "app.retention.enabled",
            "app.provider.mode", "app.mock.seed",
        )
    }

    @Test
    fun `every profile sets the polling switch explicitly and shares the engine defaults`() {
        for (name in listOf("application-dev.properties", "application-staging.properties", "application-prod.properties")) {
            assertThat(load(name).getProperty("app.polling.enabled")).`as`(name).isEqualTo("true")
        }
        val shared = load("application.properties")
        assertThat(shared.getProperty("app.polling.default-interval")).isEqualTo("15m")
        val names: Set<String> = shared.stringPropertyNames()
        assertThat(names).contains(
            "app.polling.tick-seconds", "app.polling.lease-seconds", "app.polling.overlap-seconds", "app.polling.max-backoff",
        )
        assertThat(names).doesNotContain("app.polling.enabled")
    }

    @Test
    fun `every profile sets the reply retry switch explicitly and shares the retry defaults (ADR 0006)`() {
        for (name in listOf("application-dev.properties", "application-staging.properties", "application-prod.properties")) {
            assertThat(load(name).getProperty("app.replies.retry.enabled")).`as`(name).isEqualTo("true")
        }
        val shared = load("application.properties")
        assertThat(shared.getProperty("app.replies.retry.max-attempts")).isEqualTo("5")
        val names: Set<String> = shared.stringPropertyNames()
        assertThat(names).contains(
            "app.replies.retry.tick-seconds", "app.replies.retry.base-delay", "app.replies.retry.max-delay",
            "app.replies.retry.stale-after", "app.replies.retry.batch-size",
        )
        assertThat(names).doesNotContain("app.replies.retry.enabled")
    }

    @Test
    fun `reply publishing is fake-only in dev and staging and disabled in prod (ADR 0006)`() {
        assertThat(load("application-dev.properties").getProperty("app.replies.publish-mode")).isEqualTo("fake-only")
        assertThat(load("application-staging.properties").getProperty("app.replies.publish-mode")).isEqualTo("fake-only")
        assertThat(load("application-prod.properties").getProperty("app.replies.publish-mode")).isEqualTo("disabled")
        val shared: Set<String> = load("application.properties").stringPropertyNames()
        assertThat(shared).doesNotContain("app.replies.publish-mode")
        // No profile file carries a token key: it only ever comes from the environment.
        for (name in listOf("application.properties", "application-dev.properties", "application-staging.properties", "application-prod.properties")) {
            val names: Set<String> = load(name).stringPropertyNames()
            assertThat("TOKEN_ENCRYPTION_KEY" in names).`as`("$name has no token key").isFalse()
        }
    }

    @Test
    fun `google is on everywhere, on the fake server in dev and on Google's hosts elsewhere (ADR 0006)`() {
        for (name in listOf("application-dev.properties", "application-staging.properties", "application-prod.properties")) {
            val props = load(name)
            assertThat(props.getProperty("app.google.enabled")).`as`(name).isEqualTo("true")
            // The client secret is never committed, not even a fake one.
            assertThat(props.getProperty("app.google.client-secret")).`as`(name).isEqualTo("\${GOOGLE_CLIENT_SECRET:}")
            for (url in GoogleHosts.URL_PROPERTIES) {
                val value = props.getProperty(url)
                assertThat(value).`as`("$name $url").isNotBlank()
                assertThat(GoogleHosts.isGoogleUrl(value)).`as`("$name $url").isEqualTo(name != "application-dev.properties")
            }
        }
        assertThat(load("application.properties").stringPropertyNames().none { it.startsWith("app.google.") }).isTrue()
    }

    @Test
    fun `only dev uses the mock provider and seeds demo data (ADR 0005)`() {
        assertThat(load("application-dev.properties").getProperty("app.provider.mode")).isEqualTo("mock")
        assertThat(load("application-dev.properties").getProperty("app.mock.seed")).isEqualTo("true")
        for (name in listOf("application-staging.properties", "application-prod.properties")) {
            assertThat(load(name).getProperty("app.provider.mode")).`as`(name).isEqualTo("live")
            assertThat(load(name).getProperty("app.mock.seed")).`as`(name).isEqualTo("false")
        }
    }

    @Test
    fun `dev keeps the local password and both screens and turns retention off`() {
        val dev = load("application-dev.properties")
        assertThat(dev.getProperty("spring.datasource.password")).isEqualTo("noa")
        assertThat(dev.getProperty("app.status.enabled")).isEqualTo("true")
        assertThat(dev.getProperty("app.ui.enabled")).isEqualTo("true")
        assertThat(dev.getProperty("app.retention.enabled")).isEqualTo("false")
        assertThat(dev.getProperty("logging.level.com.example.helloworld")).isEqualTo("DEBUG")
    }

    @Test
    fun `staging and prod require the password from the environment and run retention`() {
        for (name in listOf("application-staging.properties", "application-prod.properties")) {
            val props = load(name)
            assertThat(props.getProperty("spring.datasource.password")).`as`(name).isEqualTo("\${DB_PASSWORD}")
            assertThat(props.getProperty("app.status.enabled")).`as`(name).isEqualTo("false")
            assertThat(props.getProperty("app.ui.enabled")).`as`(name).isEqualTo("false")
            assertThat(props.getProperty("app.retention.enabled")).`as`(name).isEqualTo("true")
            assertThat(props.getProperty("logging.level.com.example.helloworld")).`as`(name).isEqualTo("INFO")
        }
    }
}
