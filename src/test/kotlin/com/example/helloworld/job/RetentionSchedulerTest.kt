package com.example.helloworld.job

import com.example.helloworld.application.retention.RetentionService
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

/** The scheduler only triggers; a failed run is handed to the service to record (ADR 0004). */
class RetentionSchedulerTest {

    @Test
    fun `a failing run is recorded by the service and rethrown`() {
        val service = mock(RetentionService::class.java)
        val failure = IllegalStateException("boom")
        doThrow(failure).`when`(service).run()

        assertThatThrownBy { RetentionScheduler(service).runRetention() }.isSameAs(failure)
        verify(service).recordFailure(failure)
    }
}
