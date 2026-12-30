package com.mkkh01.livegametranslator.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureRecoveryTest {

    @Test
    fun `a SecurityException means the system revoked the capture and only fresh consent helps`() {
        assertEquals(
            CaptureRecovery.Decision.REAUTH,
            CaptureRecovery.decide(SecurityException("bad"), consecutiveFailures = 0),
        )
    }

    @Test
    fun `a transient error is retried while there is room`() {
        assertEquals(
            CaptureRecovery.Decision.RETRY,
            CaptureRecovery.decide(IllegalStateException("flaky"), consecutiveFailures = 0),
        )
        assertEquals(
            CaptureRecovery.Decision.RETRY,
            CaptureRecovery.decide(IllegalStateException("flaky"), consecutiveFailures = 1),
        )
    }

    @Test
    fun `repeated failures give up and ask for consent`() {
        assertEquals(
            CaptureRecovery.Decision.REAUTH,
            CaptureRecovery.decide(IllegalStateException("flaky"), consecutiveFailures = 2),
        )
    }

    @Test
    fun `a null error with failures still reauths at the cap`() {
        assertEquals(
            CaptureRecovery.Decision.RETRY,
            CaptureRecovery.decide(null, consecutiveFailures = 0),
        )
        assertEquals(
            CaptureRecovery.Decision.REAUTH,
            CaptureRecovery.decide(null, consecutiveFailures = 2),
        )
    }
}
