package com.example.helloworld.job

import com.example.helloworld.application.sync.PollingService
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/**
 * Triggers polling every `app.polling.tick-seconds` (ADR 0005). It only calls the application
 * layer; leases, runs, failures and backoff are handled there. Set explicitly in every profile,
 * because a missing switch means on.
 */
@Component
@ConditionalOnProperty(prefix = "app.polling", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class PollingScheduler(private val polling: PollingService) {

    @Scheduled(
        fixedDelayString = "\${app.polling.tick-seconds:30}",
        initialDelayString = "\${app.polling.tick-seconds:30}",
        timeUnit = TimeUnit.SECONDS,
    )
    fun tick() {
        polling.runDue()
    }
}
