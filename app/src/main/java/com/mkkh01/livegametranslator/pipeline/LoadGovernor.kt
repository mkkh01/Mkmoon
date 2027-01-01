package com.mkkh01.livegametranslator.pipeline

/**
 * Adaptive frame pacing.
 *
 * On a static PDF the pipeline can afford 3-4 analyses per second; in a game that is rendering at
 * 120 fps and competing for the CPU, the same rate means OCR never keeps up, frames pile up and the
 * whole device feels stuck (and the system may kill or freeze us). The governor watches how long an
 * OCR pass takes and how many translations are queued, and asks the capture layer for a slower or
 * faster rate accordingly.
 *
 * Pure Kotlin, unit tested.
 */
class LoadGovernor(
    private val minIntervalMs: Long = 180L,
    private val maxIntervalMs: Long = 900L,
    initialIntervalMs: Long = 280L,
) {
    private var gameMode = false
    fun setGameMode(enabled: Boolean) {
        gameMode = enabled
        if (enabled) intervalMs = intervalMs.coerceAtLeast(280L)
    }
    @Volatile
    private var intervalMs: Long = initialIntervalMs.coerceIn(minIntervalMs, maxIntervalMs)

    fun recommendedIntervalMs(): Long = intervalMs

    /**
     * @param ocrMs duration of the last OCR pass.
     * @param backlog number of regions still waiting for a translation.
     */
    fun report(ocrMs: Long, backlog: Int) {
        val current = intervalMs
        val overloaded = ocrMs > OVERLOAD_OCR_MS || backlog > OVERLOAD_BACKLOG
        val idle = ocrMs in 1 until COMFORT_OCR_MS && backlog <= COMFORT_BACKLOG
        val next = when {
            overloaded -> (current * 1.35f).toLong()
            idle -> (current * 0.95f).toLong()
            else -> current
        }
        val effectiveMin = if (gameMode) maxOf(minIntervalMs, 280L) else minIntervalMs
        intervalMs = next.coerceIn(effectiveMin, maxIntervalMs)
    }

    /** Explains the current pacing to the diagnostics screen. */
    fun describe(): String = "${intervalMs}ms"

    fun reset() {
        intervalMs = 280L
    }

    private companion object {
        const val OVERLOAD_OCR_MS = 700L
        const val OVERLOAD_BACKLOG = 12
        const val COMFORT_OCR_MS = 260L
        const val COMFORT_BACKLOG = 4
    }
}
