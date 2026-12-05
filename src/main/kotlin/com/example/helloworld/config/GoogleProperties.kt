package com.example.helloworld.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Google Business Profile settings (ADR 0006, sections 2 and 8). Every base URL is configurable so
 * tests and dev can point the real adapter at a fake server; prod must use Google's own hosts
 * (enforced by [ProfileSafetyCheck] through [GoogleHosts]). Client ID, secret and redirect URI come
 * from the environment (`GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `GOOGLE_REDIRECT_URI`).
 */
@ConfigurationProperties(prefix = "app.google")
data class GoogleProperties(
    val enabled: Boolean = false,
    val clientId: String = "",
    val clientSecret: String = "",
    val redirectUri: String = "",
    val authUri: String = "https://accounts.google.com/o/oauth2/v2/auth",
    val tokenUri: String = "https://oauth2.googleapis.com/token",
    val revokeUri: String = "https://oauth2.googleapis.com/revoke",
    val accountManagementBaseUrl: String = "https://mybusinessaccountmanagement.googleapis.com",
    val businessInformationBaseUrl: String = "https://mybusinessbusinessinformation.googleapis.com",
    val verificationsBaseUrl: String = "https://mybusinessverifications.googleapis.com",
    val reviewsBaseUrl: String = "https://mybusiness.googleapis.com",
    val connectTimeout: Duration = Duration.ofSeconds(10),
    val readTimeout: Duration = Duration.ofSeconds(30),
) {
    /** Never prints the client secret. */
    override fun toString() =
        "GoogleProperties(enabled=$enabled, clientId=$clientId, redirectUri=$redirectUri, reviewsBaseUrl=$reviewsBaseUrl)"

    companion object {
        /** The only OAuth scope the adapter asks for; every call it makes accepts it. */
        const val SCOPE = "https://www.googleapis.com/auth/business.manage"
    }
}
