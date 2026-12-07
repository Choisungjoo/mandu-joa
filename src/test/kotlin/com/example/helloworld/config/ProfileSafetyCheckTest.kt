package com.example.helloworld.config

import com.example.helloworld.HelloWorldApplication
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.mock.env.MockEnvironment

class ProfileSafetyCheckTest {

    private fun env(profile: String, vararg props: Pair<String, String>) = MockEnvironment().apply {
        setActiveProfiles(profile)
        props.forEach { (k, v) -> setProperty(k, v) }
    }

    private fun problems(profile: String, vararg props: Pair<String, String>) =
        ProfileSafetyCheck.problems(env(profile, *props))

    private val validKey = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })

    private val safe = arrayOf(
        "app.status.enabled" to "false",
        "app.ui.enabled" to "false",
        "spring.datasource.url" to "jdbc:postgresql://db:5432/mandujoa",
        "spring.datasource.username" to "mandujoa",
        "spring.datasource.password" to "s3cret",
        ProfileSafetyCheck.TOKEN_KEY_ENV to validKey,
        ProfileSafetyCheck.PUBLISH_MODE to "disabled",
    )

    private val googleInProd = GoogleHosts.URL_PROPERTIES.map { it to "https://mybusiness.googleapis.com" }.toTypedArray() +
        arrayOf(
            "app.google.enabled" to "true",
            "GOOGLE_CLIENT_ID" to "client-id",
            "GOOGLE_CLIENT_SECRET" to "client-secret",
            "GOOGLE_REDIRECT_URI" to "https://staging.example.test/api/oauth/google/callback",
        )

    @Test
    fun `dev allows the dev password and both screens`() {
        assertThat(problems("dev", "spring.datasource.password" to "noa", "app.status.enabled" to "true", "app.ui.enabled" to "true")).isEmpty()
    }

    @Test
    fun `prod with safe settings starts`() {
        assertThat(problems("prod", *safe)).isEmpty()
        assertThat(problems("prod", *safe, "app.provider.mode" to "live")).isEmpty()
    }

    @Test
    fun `prod refuses the status screen, also when the setting is missing`() {
        assertThat(problems("prod", *safe, "app.status.enabled" to "true")).singleElement().asString().contains("app.status.enabled")
        val withoutStatus = safe.filterNot { it.first == "app.status.enabled" }.toTypedArray()
        assertThat(problems("prod", *withoutStatus)).singleElement().asString().contains("app.status.enabled")
    }

    @Test
    fun `prod refuses the user screens, also when the setting is missing`() {
        assertThat(problems("prod", *safe, "app.ui.enabled" to "true")).singleElement().asString().contains("app.ui.enabled")
        val withoutUi = safe.filterNot { it.first == "app.ui.enabled" }.toTypedArray()
        assertThat(problems("prod", *withoutUi)).singleElement().asString().contains("app.ui.enabled")
    }

    @Test
    fun `prod refuses mock providers`() {
        assertThat(problems("prod", *safe, "app.provider.mode" to "mock")).singleElement().asString().contains("mock")
    }

    @Test
    fun `staging may switch the status screen and the user screens on`() {
        assertThat(problems("staging", *safe, "app.status.enabled" to "true", "app.ui.enabled" to "true")).isEmpty()
    }

    @Test
    fun `staging and prod refuse the dev password`() {
        for (profile in listOf("staging", "prod")) {
            assertThat(problems(profile, *safe, "spring.datasource.password" to "noa"))
                .`as`(profile).singleElement().asString().contains("\"noa\"")
        }
    }

    @Test
    fun `staging and prod report a missing password clearly`() {
        for (profile in listOf("staging", "prod")) {
            assertThat(problems(profile, *safe, "spring.datasource.password" to "\${DB_PASSWORD}"))
                .`as`(profile).singleElement().asString().contains("DB_PASSWORD")
        }
    }

    @Test
    fun `staging and prod report a missing database URL and user`() {
        for (profile in listOf("staging", "prod")) {
            val urlAndUserMissing = safe.filterNot { it.first.startsWith("spring.datasource.u") }.toTypedArray()
            assertThat(problems(profile, *urlAndUserMissing))
                .`as`(profile)
                .anySatisfy { assertThat(it).contains("SPRING_DATASOURCE_URL") }
                .anySatisfy { assertThat(it).contains("SPRING_DATASOURCE_USERNAME") }
                .hasSize(2)
        }
    }

    // --- ADR 0006 ----------------------------------------------------------------

    @Test
    fun `staging and prod need a valid 32-byte token encryption key`() {
        for (profile in listOf("staging", "prod")) {
            val withoutKey = safe.filterNot { it.first == ProfileSafetyCheck.TOKEN_KEY_ENV }.toTypedArray()
            assertThat(problems(profile, *withoutKey)).`as`(profile).singleElement().asString().contains("TOKEN_ENCRYPTION_KEY is not set")
            assertThat(problems(profile, *safe, ProfileSafetyCheck.TOKEN_KEY_ENV to "c2hvcnQ="))
                .`as`(profile).singleElement().asString().contains("exactly 32 bytes")
            assertThat(problems(profile, *safe, ProfileSafetyCheck.TOKEN_KEY_ENV to "%%%"))
                .`as`(profile).singleElement().asString().contains("not valid base64")
        }
        // dev may run without a key (a temporary one is generated)
        assertThat(problems("dev")).isEmpty()
    }

    @Test
    fun `live publishing is refused everywhere, and prod only allows disabled`() {
        for (profile in listOf("dev", "staging", "prod")) {
            assertThat(problems(profile, *safe, ProfileSafetyCheck.PUBLISH_MODE to "live"))
                .`as`(profile).singleElement().asString().contains("live is refused")
        }
        assertThat(problems("prod", *safe, ProfileSafetyCheck.PUBLISH_MODE to "fake-only"))
            .singleElement().asString().contains("must be disabled in prod")
        assertThat(problems("staging", *safe, ProfileSafetyCheck.PUBLISH_MODE to "fake-only")).isEmpty()
        val unset = safe.filterNot { it.first == ProfileSafetyCheck.PUBLISH_MODE }.toTypedArray()
        assertThat(problems("prod", *unset)).singleElement().asString().contains("was unset")
    }

    @Test
    fun `google outside dev needs its client settings, and prod only real https Google URLs`() {
        assertThat(problems("prod", *safe, *googleInProd)).isEmpty()

        val noSecret = googleInProd.filterNot { it.first == "GOOGLE_CLIENT_SECRET" }.toTypedArray()
        assertThat(problems("staging", *safe, *noSecret)).singleElement().asString().contains("GOOGLE_CLIENT_SECRET")

        assertThat(problems("prod", *safe, *googleInProd, "app.google.reviews-base-url" to "http://test-google:8080"))
            .singleElement().asString().contains("app.google.reviews-base-url")
        assertThat(problems("prod", *safe, *googleInProd, "app.google.token-uri" to "https://evil.example/googleapis.com"))
            .singleElement().asString().contains("app.google.token-uri")

        // dev points Google at the fake server without client secrets
        assertThat(problems("dev", "app.google.enabled" to "true", "app.google.reviews-base-url" to "http://test-google:8080")).isEmpty()
    }

    @Test
    fun `google hosts are recognised strictly`() {
        assertThat(GoogleHosts.isGoogleUrl("https://mybusiness.googleapis.com/v4")).isTrue()
        assertThat(GoogleHosts.isGoogleUrl("https://oauth2.googleapis.com/token")).isTrue()
        assertThat(GoogleHosts.isGoogleUrl("https://accounts.google.com/o/oauth2/v2/auth")).isTrue()
        assertThat(GoogleHosts.isGoogleUrl("http://mybusiness.googleapis.com")).isFalse()
        assertThat(GoogleHosts.isGoogleUrl("https://googleapis.com.evil.example")).isFalse()
        assertThat(GoogleHosts.isGoogleUrl("http://mandujoa.local/test-google/")).isFalse()
        assertThat(GoogleHosts.isGoogleUrl("not a url")).isFalse()
    }

    @Test
    fun `the real application stops before connecting to the database`() {
        // No database is running for this test, so getting this message proves the check ran first.
        assertThatThrownBy {
            SpringApplicationBuilder(HelloWorldApplication::class.java)
                .profiles("prod")
                // Command-line arguments override the profile files, as environment variables would.
                .run(
                    "--app.status.enabled=true",
                    "--spring.datasource.url=jdbc:postgresql://db:5432/mandujoa",
                    "--spring.datasource.username=mandujoa",
                    "--spring.datasource.password=s3cret",
                )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Refusing to start").hasMessageContaining("app.status.enabled")
    }
}
