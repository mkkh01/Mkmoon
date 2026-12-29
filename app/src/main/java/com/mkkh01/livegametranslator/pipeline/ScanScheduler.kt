package com.mkkh01.livegametranslator.pipeline

/** What the OCR stage should do for the current frame. */
data class ScanPlan(
    /** False when the frame can be skipped entirely (nothing changed and no rescan is due). */
    val runOcr: Boolean,
    /** True when the whole frame must be recognised, not just the changed regions. */
    val fullScreen: Boolean,
)

/**
 * Decides *when* OCR runs.
 *
 * v1.0.3 and earlier recognised text only inside the regions that changed between two frames.
 * That is cheap and perfect for animated dialogue, but it meant that a **static screen** (a PDF
 * page, a menu, the app drawer) was read at most once — and if that single early pass was poor or
 * mapped onto the wrong regions, nothing was ever translated again.
 *
 * The scheduler fixes that by demanding a **whole-screen pass** at a fixed interval, regardless of
 * whether anything changed. Changed regions still get a cheap targeted pass in between, so motion
 * is translated quickly while static content is re-checked about once a second.
 *
 * Pure Kotlin, no Android dependencies, unit tested.
 */
class ScanScheduler(
    fullScanIntervalMs: Long = DEFAULT_FULL_SCAN_INTERVAL_MS,
    /** Maximum targeted (changed-region) passes allowed between two whole-screen passes. */
    private val maxRegionScansBetweenFullScans: Int = 2,
) {
    @Volatile
    private var fullScanIntervalMs: Long = fullScanIntervalMs.coerceAtLeast(300L)
    private var lastFullScanAtMs = Long.MIN_VALUE
    private var regionScansSinceFullScan = 0

    /** Game mode stretches the whole-screen pass; a PDF keeps the fast default. */
    fun updateInterval(intervalMs: Long) {
        fullScanIntervalMs = intervalMs.coerceAtLeast(300L)
    }

    fun reset() {
        lastFullScanAtMs = Long.MIN_VALUE
        regionScansSinceFullScan = 0
    }

    /**
     * @param changedRegions how many regions the change detector reported for this frame.
     */
    fun decide(nowMs: Long, changedRegions: Int): ScanPlan {
        val fullScanDue = lastFullScanAtMs == Long.MIN_VALUE ||
            nowMs - lastFullScanAtMs >= fullScanIntervalMs ||
            regionScansSinceFullScan >= maxRegionScansBetweenFullScans
        if (fullScanDue) {
            lastFullScanAtMs = nowMs
            regionScansSinceFullScan = 0
            return ScanPlan(runOcr = true, fullScreen = true)
        }
        if (changedRegions > 0) {
            regionScansSinceFullScan++
            return ScanPlan(runOcr = true, fullScreen = false)
        }
        return ScanPlan(runOcr = false, fullScreen = false)
    }

    /** Forces the next decision to be a whole-screen pass (used on resume). */
    fun requestFullScan() {
        lastFullScanAtMs = Long.MIN_VALUE
        regionScansSinceFullScan = 0
    }

    companion object {
        const val DEFAULT_FULL_SCAN_INTERVAL_MS = 1_200L
    }
}
