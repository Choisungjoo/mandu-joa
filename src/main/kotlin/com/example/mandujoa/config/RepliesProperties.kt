package com.example.mandujoa.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Reply publishing settings (ADR 0006, section 5). `publish-mode` and `retry.enabled` are set in
 * every profile file; the retry timings are shared defaults in `application.properties`.
 */
@ConfigurationProperties(prefix = "app.replies")
data class RepliesProperties(
    /**
     * `fake-only`, `disabled` or `live` (refused at startup: the provider's API access is not approved yet, ADR 0009 §7). A missing or
     * unknown value is treated as `disabled`.
     */
    val publishMode: String? = null,
    val retry: Retry = Retry(),
) {
    data class Retry(
        /** Switches the scheduled retry job; a publish still runs once at once when it is off. */
        val enabled: Boolean = true,
        /** How often the job looks for due publications. */
        val tickSeconds: Long = 30,
        /** Attempts per publication (the first one included) before it ends as FAILED. */
        val maxAttempts: Int = 5,
        /** Delay after the first retryable failure; doubled after each further one. */
        val baseDelay: Duration = Duration.ofSeconds(30),
        val maxDelay: Duration = Duration.ofMinutes(30),
        /** An attempt still IN_PROGRESS after this long was interrupted (e.g. a restart) and is queued again. */
        val staleAfter: Duration = Duration.ofMinutes(5),
        /** How many due publications one tick runs at most. */
        val batchSize: Int = 20,
    ) {
        init {
            require(tickSeconds > 0) { "app.replies.retry.tick-seconds must be positive" }
            require(maxAttempts >= 1) { "app.replies.retry.max-attempts must be at least 1" }
            require(!baseDelay.isNegative && !baseDelay.isZero) { "app.replies.retry.base-delay must be positive" }
            require(maxDelay >= baseDelay) { "app.replies.retry.max-delay must not be shorter than base-delay" }
            require(staleAfter.seconds >= 60) { "app.replies.retry.stale-after must be at least 60s" }
            require(batchSize > 0) { "app.replies.retry.batch-size must be positive" }
        }
    }
}
