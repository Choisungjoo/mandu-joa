package com.example.helloworld.job

import com.example.helloworld.application.replies.ReplyService
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/**
 * Retries reply publications after temporary failures, and requeues interrupted ones, every
 * `app.replies.retry.tick-seconds` (ADR 0006, section 5). It only calls the application layer, which
 * claims each publication, records every outcome and audits it. Set explicitly in every profile,
 * because a missing switch means on.
 */
@Component
@ConditionalOnProperty(prefix = "app.replies.retry", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class ReplyRetryScheduler(private val replies: ReplyService) {

    @Scheduled(
        fixedDelayString = "\${app.replies.retry.tick-seconds:30}",
        initialDelayString = "\${app.replies.retry.tick-seconds:30}",
        timeUnit = TimeUnit.SECONDS,
    )
    fun tick() {
        replies.runDue()
    }
}
