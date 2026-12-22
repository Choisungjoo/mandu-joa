package com.example.mandujoa.config

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent
import org.springframework.context.ApplicationListener
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles

/**
 * Refuses to start staging or production with development-only settings (ADR 0002, section 3), and
 * any profile it does not know: a typo such as `production` would skip every check below, and a
 * missing switch means on.
 *
 * Runs as soon as the configuration is read, before any bean is created, so a bad
 * deployment stops before it connects to the database. Environment variables can
 * override the profile files, so the files alone cannot guarantee these values.
 * Registered in `META-INF/spring.factories`.
 */
class ProfileSafetyCheck : ApplicationListener<ApplicationEnvironmentPreparedEvent> {

    override fun onApplicationEvent(event: ApplicationEnvironmentPreparedEvent) {
        val problems = problems(event.environment)
        check(problems.isEmpty()) {
            "Refusing to start with profile(s) ${event.environment.activeProfiles.toList()}:\n" +
                problems.joinToString("\n") { " - $it" }
        }
    }

    companion object {
        /** The dev-only database password from application-dev.properties. */
        const val DEV_PASSWORD = "noa"
        /** The first owner's password in .env.example: public, so only dev may use it. */
        const val EXAMPLE_OWNER_PASSWORD = "change-me-please"

        fun problems(env: Environment): List<String> {
            val prod = env.acceptsProfiles(Profiles.of("prod"))
            val staging = env.acceptsProfiles(Profiles.of("staging"))
            val problems = mutableListOf<String>()

            if (!env.acceptsProfiles(Profiles.of("dev", "staging", "prod"))) {
                problems += "SPRING_PROFILES_ACTIVE must be dev, staging or prod, was ${env.activeProfiles.joinToString(",")}"
            }
            if (prod) {
                // The screen controllers treat a missing switch as on, so this does too.
                if (env.getProperty("app.status.enabled", Boolean::class.java, true)) {
                    problems += "app.status.enabled must be false in prod (the operator status screen is open without a login)"
                }
                if (env.getProperty("app.ui.enabled", Boolean::class.java, true)) {
                    problems += "app.ui.enabled must be false in prod (the user screens are not released for production yet)"
                }
                if (env.getProperty("app.provider.mode").equals("mock", ignoreCase = true)) {
                    problems += "app.provider.mode must not be mock in prod"
                }
            }
            if (prod || staging) {
                // Only application-dev.properties has a URL and user; servers supply their own.
                if (env.getProperty("spring.datasource.url").isNullOrBlank()) {
                    problems += "the database URL is not set: set SPRING_DATASOURCE_URL"
                }
                if (env.getProperty("spring.datasource.username").isNullOrBlank()) {
                    problems += "the database user is not set: set SPRING_DATASOURCE_USERNAME"
                }
                val password = try {
                    env.getProperty("spring.datasource.password")
                } catch (e: IllegalArgumentException) {
                    problems += "the database password is not set: set DB_PASSWORD or SPRING_DATASOURCE_PASSWORD"
                    null
                }
                if (password == DEV_PASSWORD) {
                    problems += "the database password must not be the dev value \"$DEV_PASSWORD\""
                }
                if (env.getProperty("BOOTSTRAP_OWNER_PASSWORD") == EXAMPLE_OWNER_PASSWORD) {
                    problems += "BOOTSTRAP_OWNER_PASSWORD must not be the example value from .env.example"
                }
                tokenKeyProblem(env.getProperty(TOKEN_KEY_ENV))?.let { problems += it }
            }
            problems += googleProblems(env, prod)
            problems += publishModeProblems(env.getProperty(PUBLISH_MODE), prod)
            return problems
        }

        // --- ADR 0006 (Google Business Profile) ---------------------------------

        const val TOKEN_KEY_ENV = "TOKEN_ENCRYPTION_KEY"
        const val PUBLISH_MODE = "app.replies.publish-mode"
        private val GOOGLE_CLIENT_ENV = listOf("GOOGLE_CLIENT_ID", "GOOGLE_CLIENT_SECRET", "GOOGLE_REDIRECT_URI")

        /** Staging and prod need a real AES-256 key: base64 that decodes to exactly 32 bytes. */
        private fun tokenKeyProblem(value: String?): String? {
            if (value.isNullOrBlank()) return "$TOKEN_KEY_ENV is not set (base64 of 32 random bytes)"
            val bytes = try {
                java.util.Base64.getDecoder().decode(value.trim())
            } catch (e: IllegalArgumentException) {
                return "$TOKEN_KEY_ENV is not valid base64"
            }
            return if (bytes.size == 32) null else "$TOKEN_KEY_ENV must decode to exactly 32 bytes, not ${bytes.size}"
        }

        private fun googleProblems(env: Environment, prod: Boolean): List<String> {
            if (!env.getProperty("app.google.enabled", Boolean::class.java, false)) return emptyList()
            val problems = mutableListOf<String>()
            if (!env.acceptsProfiles(Profiles.of("dev"))) {
                GOOGLE_CLIENT_ENV.filter { env.getProperty(it).isNullOrBlank() }
                    .forEach { problems += "$it is required when app.google.enabled is true" }
            }
            if (prod) {
                for (property in GoogleHosts.URL_PROPERTIES) {
                    val url = env.getProperty(property)
                    if (url.isNullOrBlank() || !GoogleHosts.isGoogleUrl(url)) {
                        problems += "$property must be an https Google URL in prod, was ${url ?: "unset"}"
                    }
                }
            }
            return problems
        }

        /** No real Google reply goes out in Ticket 5 (ADR 0009 §7); prod refuses publishing altogether (ADR 0006). */
        private fun publishModeProblems(mode: String?, prod: Boolean): List<String> = when {
            mode.equals("live", ignoreCase = true) ->
                listOf("$PUBLISH_MODE=live is refused: live publishing is off until the provider's API access is approved (ADR 0009 §7)")
            prod && !mode.equals("disabled", ignoreCase = true) ->
                listOf("$PUBLISH_MODE must be disabled in prod, was ${mode ?: "unset"}")
            else -> emptyList()
        }
    }
}

/**
 * Which URLs are Google's own (ADR 0006): used by the prod startup check and, at publish time,
 * by `fake-only`, which publishes to a Google adapter only when it points somewhere else.
 */
object GoogleHosts {
    /** Every Google endpoint the adapter calls; all are settings so tests and dev can use a fake server. */
    val URL_PROPERTIES = listOf(
        "app.google.auth-uri",
        "app.google.token-uri",
        "app.google.revoke-uri",
        "app.google.account-management-base-url",
        "app.google.business-information-base-url",
        "app.google.verifications-base-url",
        "app.google.reviews-base-url",
    )

    fun isGoogleUrl(url: String): Boolean {
        val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            (host == "googleapis.com" || host.endsWith(".googleapis.com") || host == "accounts.google.com")
    }

    /**
     * True when [url] may reach Google, whatever the scheme. Used by `fake-only` publishing, so it
     * fails closed: a URL without a readable host counts as Google.
     */
    fun pointsAtGoogle(url: String): Boolean {
        val host = runCatching { java.net.URI(url.trim()).host }.getOrNull()?.lowercase()?.trimEnd('.') ?: return true
        return host == "google.com" || host.endsWith(".google.com") || host == "googleapis.com" || host.endsWith(".googleapis.com")
    }
}
