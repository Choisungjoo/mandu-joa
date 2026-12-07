package com.example.mandujoa.job

import com.example.mandujoa.application.replies.ReplyService
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

/** The scheduler only triggers the application layer (ADR 0006, section 5). */
class ReplyRetrySchedulerTest {

    @Test
    fun `each tick retries the due publications`() {
        val replies = mock(ReplyService::class.java)
        ReplyRetryScheduler(replies).tick()
        verify(replies).runDue()
    }
}
