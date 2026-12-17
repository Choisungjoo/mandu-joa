package com.example.mandujoa.application.replies

import com.example.mandujoa.config.GoogleHosts
import com.example.mandujoa.config.GoogleProperties
import com.example.mandujoa.config.RepliesProperties
import org.springframework.stereotype.Component

/**
 * Whether a reply may go to a provider now (ADR 0006, section 5, `app.replies.publish-mode`).
 * ProfileSafetyCheck checks the setting at startup; this checks it again for every request and
 * every attempt, so a queued retry never outlives a change of mode.
 *
 * | Mode        | Allowed                                                                  |
 * |-------------|--------------------------------------------------------------------------|
 * | `fake-only` | the mock provider, and Google only while none of its URLs points at Google |
 * | `disabled`  | nothing (also a missing or unknown value)                                 |
 * | `live`      | nothing: the provider's API access is not approved yet (ADR 0009 §7)      |
 */
@Component
class PublishPolicy(private val replies: RepliesProperties, private val google: GoogleProperties) {

    enum class Mode(val value: String) { FAKE_ONLY("fake-only"), DISABLED("disabled"), LIVE("live") }

    val mode: Mode
        get() = Mode.entries.firstOrNull { it.value.equals(replies.publishMode?.trim(), ignoreCase = true) } ?: Mode.DISABLED

    /** Null when replies to [providerCode] may be published now; otherwise the reason, for the screen and the audit trail. */
    fun refusal(providerCode: String): String? = when (mode) {
        Mode.DISABLED -> "Publishing replies is disabled here (app.replies.publish-mode=${replies.publishMode ?: "unset"})"
        Mode.LIVE -> LIVE_OFF
        Mode.FAKE_ONLY -> when (providerCode) {
            MOCK -> null
            GOOGLE -> googleUrls().firstOrNull(GoogleHosts::pointsAtGoogle)?.let {
                "Publishing is fake-only and the Google adapter points at Google ($it): no real Google reply is sent"
            }
            else -> "Publishing is fake-only and $providerCode is not a fake target"
        }
    }

    /** Every URL a Google publish could reach, the OAuth ones included (a refresh may run first). */
    private fun googleUrls() = listOf(
        google.authUri, google.tokenUri, google.revokeUri, google.accountManagementBaseUrl,
        google.businessInformationBaseUrl, google.verificationsBaseUrl, google.reviewsBaseUrl,
    )

    companion object {
        /** ADR 0009 §7: login is in place; Google's API approval is still open, so no real reply is sent in Ticket 5. */
        const val LIVE_OFF = "Live publishing is off: the provider's API access is not approved yet"
        private const val MOCK = "MOCK"
        private const val GOOGLE = "GOOGLE_BUSINESS_PROFILE"
    }
}
