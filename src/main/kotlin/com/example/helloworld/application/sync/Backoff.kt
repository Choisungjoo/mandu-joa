package com.example.helloworld.application.sync

import java.time.Duration
import kotlin.random.Random

/**
 * The one backoff formula (ADR 0005): `min(interval × 2^failures, maxBackoff)` plus up to 10 %
 * jitter, so instances that failed together do not retry together.
 */
class Backoff(private val maxBackoff: Duration, private val random: Random = Random.Default) {

    /** Delay before the next run after the [consecutiveFailures]-th failure in a row (1 or more). */
    fun delay(interval: Duration, consecutiveFailures: Int): Duration {
        require(consecutiveFailures >= 1) { "consecutiveFailures must be at least 1" }
        val factor = 1L shl consecutiveFailures.coerceAtMost(30)
        val base = if (interval.seconds > maxBackoff.seconds / factor) maxBackoff else interval.multipliedBy(factor)
        val capped = minOf(base, maxBackoff)
        val jitterMillis = (capped.toMillis() * 0.1 * random.nextDouble()).toLong()
        return capped.plusMillis(jitterMillis)
    }
}
