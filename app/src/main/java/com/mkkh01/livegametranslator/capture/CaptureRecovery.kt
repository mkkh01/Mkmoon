package com.mkkh01.livegametranslator.capture

/**
 * Decides what to do after a capture rebuild fails.
 *
 * A MediaProjection that the system stopped cannot be revived in-process: a second
 * [android.media.projection.MediaProjectionManager.getMediaProjection] call with the same result
 * data throws [SecurityException] on every modern Android version. Continuing to retry is pointless — the only way forward is a
 * fresh user consent. Everything else (a transient virtual-display error, a slow device) may be
 * retried a couple of times before giving up as well.
 *
 * Pure Kotlin, unit tested.
 */
object CaptureRecovery {

    /** Consecutive rebuild failures after which retrying is abandoned. */
    const val MAX_CONSECUTIVE_FAILURES = 2

    enum class Decision { RETRY, REAUTH }

    fun decide(error: Throwable?, consecutiveFailures: Int): Decision = when {
        error is SecurityException -> Decision.REAUTH
        consecutiveFailures >= MAX_CONSECUTIVE_FAILURES -> Decision.REAUTH
        else -> Decision.RETRY
    }
}
