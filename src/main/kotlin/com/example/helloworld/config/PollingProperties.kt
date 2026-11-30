package com.example.helloworld.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Polling engine settings (ADR 0005, section 5). `enabled` is set in every profile file;
 * the rest are shared defaults in `application.properties`.
 */
@ConfigurationProperties(prefix = "app.polling")
data class PollingProperties(
    /** Switches the scheduled polling job; manual runs still work when it is off. */
    val enabled: Boolean = true,
    /** How often the scheduler looks for due configurations. */
    val tickSeconds: Long = 30,
    /** Interval for configurations the engine creates (default 15 minutes, as in the ticket). */
    val defaultInterval: Duration = Duration.ofMinutes(15),
    /** A run's lease expires after this long without renewal, so a crashed run frees itself. */
    val leaseSeconds: Long = 300,
    /** Incremental syncs ask for changes since the high watermark minus this overlap. */
    val overlapSeconds: Long = 300,
    /** Upper limit for exponential backoff after failures. */
    val maxBackoff: Duration = Duration.ofHours(6),
    /** How many due configurations one tick runs at most. */
    val batchSize: Int = 20,
) {
    init {
        require(tickSeconds > 0) { "app.polling.tick-seconds must be positive" }
        require(!defaultInterval.isNegative && defaultInterval.seconds >= 60) { "app.polling.default-interval must be at least 60s" }
        require(leaseSeconds > 0) { "app.polling.lease-seconds must be positive" }
        require(overlapSeconds >= 0) { "app.polling.overlap-seconds must not be negative" }
        require(batchSize > 0) { "app.polling.batch-size must be positive" }
    }
}
