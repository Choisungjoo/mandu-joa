package com.example.helloworld.application.sync

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.random.Random

class BackoffTest {

    private val interval = Duration.ofMinutes(15)

    @Test
    fun `the delay doubles with each failure in a row`() {
        val noJitter = Backoff(Duration.ofDays(1), Random(0).let { object : Random() { override fun nextBits(bitCount: Int) = 0 } })
        assertThat(noJitter.delay(interval, 1)).isEqualTo(Duration.ofMinutes(30))
        assertThat(noJitter.delay(interval, 2)).isEqualTo(Duration.ofMinutes(60))
        assertThat(noJitter.delay(interval, 3)).isEqualTo(Duration.ofMinutes(120))
    }

    @Test
    fun `the delay is capped at the maximum backoff, also for very long streaks`() {
        val backoff = Backoff(Duration.ofHours(6), Random(1))
        for (failures in listOf(5, 10, 31, 1000)) {
            assertThat(backoff.delay(interval, failures)).`as`("$failures failures")
                .isBetween(Duration.ofHours(6), Duration.ofHours(6).plusMinutes(36))
        }
    }

    @Test
    fun `jitter adds at most 10 percent`() {
        val backoff = Backoff(Duration.ofDays(1), Random(42))
        repeat(200) {
            assertThat(backoff.delay(interval, 1)).isBetween(Duration.ofMinutes(30), Duration.ofMinutes(33))
        }
    }

    @Test
    fun `there is no backoff before the first failure`() {
        assertThatThrownBy { Backoff(Duration.ofHours(6)).delay(interval, 0) }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
