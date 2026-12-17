package com.example.mandujoa.application.replies

import com.example.mandujoa.config.GoogleHosts
import com.example.mandujoa.config.GoogleProperties
import com.example.mandujoa.config.RepliesProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** `app.replies.publish-mode`, checked at every request and attempt (ADR 0006, section 5). */
class PublishPolicyTest {

    private val fakeGoogle = GoogleProperties(
        enabled = true,
        authUri = "http://mandujoa.local/test-google/o/oauth2/v2/auth",
        tokenUri = "http://test-google:8080/token",
        revokeUri = "http://test-google:8080/revoke",
        accountManagementBaseUrl = "http://test-google:8080",
        businessInformationBaseUrl = "http://test-google:8080",
        verificationsBaseUrl = "http://test-google:8080",
        reviewsBaseUrl = "http://test-google:8080",
    )

    private fun policy(mode: String?, google: GoogleProperties = fakeGoogle) = PublishPolicy(RepliesProperties(publishMode = mode), google)

    @Test
    fun `fake-only publishes to the mock and to Google only while Google is the fake server`() {
        assertThat(policy("fake-only").refusal("MOCK")).isNull()
        assertThat(policy("fake-only").refusal("GOOGLE_BUSINESS_PROFILE")).isNull()
        // Staging: Google's own hosts, so every Google publish is refused.
        assertThat(policy("fake-only", GoogleProperties()).refusal("GOOGLE_BUSINESS_PROFILE"))
            .contains("points at Google").contains("https://accounts.google.com")
        assertThat(policy("fake-only").refusal("FACEBOOK")).contains("not a fake target")
    }

    @Test
    fun `a single Google URL is enough to refuse, whatever its scheme`() {
        val oneReal = fakeGoogle.copy(reviewsBaseUrl = "http://mybusiness.googleapis.com")
        assertThat(policy("fake-only", oneReal).refusal("GOOGLE_BUSINESS_PROFILE")).contains("mybusiness.googleapis.com")
        val token = fakeGoogle.copy(tokenUri = "https://oauth2.googleapis.com/token")
        assertThat(policy("fake-only", token).refusal("GOOGLE_BUSINESS_PROFILE")).isNotNull()
    }

    @Test
    fun `disabled, live, missing and unknown modes refuse everything`() {
        for (mode in listOf("disabled", "live", null, "", "yes-please")) {
            val p = policy(mode)
            assertThat(p.refusal("MOCK")).`as`(mode).isNotNull()
            assertThat(p.refusal("GOOGLE_BUSINESS_PROFILE")).`as`(mode).isNotNull()
        }
        assertThat(policy("live").refusal("MOCK")).isEqualTo(PublishPolicy.LIVE_OFF)
        assertThat(policy(null).mode).isEqualTo(PublishPolicy.Mode.DISABLED)
        assertThat(policy(" Fake-Only ").mode).isEqualTo(PublishPolicy.Mode.FAKE_ONLY)
    }

    @Test
    fun `Google hosts are recognised and unreadable URLs count as Google`() {
        assertThat(GoogleHosts.pointsAtGoogle("https://mybusiness.googleapis.com")).isTrue()
        assertThat(GoogleHosts.pointsAtGoogle("http://accounts.google.com/o/oauth2")).isTrue()
        assertThat(GoogleHosts.pointsAtGoogle("https://GOOGLEAPIS.COM.")).isTrue()
        assertThat(GoogleHosts.pointsAtGoogle("not a url")).isTrue()
        assertThat(GoogleHosts.pointsAtGoogle("http://test-google:8080")).isFalse()
        assertThat(GoogleHosts.pointsAtGoogle("http://localhost:51234")).isFalse()
        assertThat(GoogleHosts.pointsAtGoogle("https://notgoogle.com")).isFalse()
    }
}
