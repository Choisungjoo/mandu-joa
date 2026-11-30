package com.example.helloworld.job

import com.example.helloworld.application.sync.PollingService
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

/** The scheduler only triggers the application layer (ADR 0005). */
class PollingSchedulerTest {

    @Test
    fun `each tick runs the due configurations`() {
        val polling = mock(PollingService::class.java)
        PollingScheduler(polling).tick()
        verify(polling).runDue()
    }
}
