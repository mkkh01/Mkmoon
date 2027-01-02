package com.mkkh01.livegametranslator.pipeline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the 1.0.3 defect: on a static screen (a PDF page, a menu) OCR ran at most
 * once, so nothing was ever translated. The scheduler now forces periodic whole-screen passes.
 */
class ScanSchedulerTest {

    @Test
    fun `the first frame always gets a whole-screen pass`() {
        val plan = ScanScheduler(fullScanIntervalMs = 1_200).decide(nowMs = 0, changedRegions = 0)
        assertTrue(plan.runOcr)
        assertTrue(plan.fullScreen)
    }

    @Test
    fun `a changed frame right after a full pass uses a cheap region pass`() {
        val scheduler = ScanScheduler(fullScanIntervalMs = 1_200)
        scheduler.decide(nowMs = 1_000, changedRegions = 0)
        val plan = scheduler.decide(nowMs = 1_100, changedRegions = 3)
        assertTrue(plan.runOcr)
        assertFalse(plan.fullScreen)
    }

    @Test
    fun `a static frame between full passes is skipped`() {
        val scheduler = ScanScheduler(fullScanIntervalMs = 1_200)
        scheduler.decide(nowMs = 1_000, changedRegions = 0)
        val plan = scheduler.decide(nowMs = 1_400, changedRegions = 0)
        assertFalse(plan.runOcr)
        assertFalse(plan.fullScreen)
    }

    @Test
    fun `a static screen is re-read when the full-scan interval elapses`() {
        val scheduler = ScanScheduler(fullScanIntervalMs = 1_200)
        scheduler.decide(nowMs = 1_000, changedRegions = 0)
        scheduler.decide(nowMs = 1_500, changedRegions = 0)
        val plan = scheduler.decide(nowMs = 2_250, changedRegions = 0)
        assertTrue(plan.runOcr)
        assertTrue(plan.fullScreen)
    }

    @Test
    fun `a busy screen still gets a whole-screen pass after a few region passes`() {
        val scheduler = ScanScheduler(fullScanIntervalMs = 60_000, maxRegionScansBetweenFullScans = 2)
        scheduler.decide(nowMs = 0, changedRegions = 0)
        assertFalse(scheduler.decide(nowMs = 100, changedRegions = 1).fullScreen)
        assertFalse(scheduler.decide(nowMs = 200, changedRegions = 1).fullScreen)
        assertTrue(scheduler.decide(nowMs = 300, changedRegions = 1).fullScreen)
    }

    @Test
    fun `requestFullScan forces the next decision to read the whole screen`() {
        val scheduler = ScanScheduler(fullScanIntervalMs = 60_000)
        scheduler.decide(nowMs = 0, changedRegions = 0)
        assertFalse(scheduler.decide(nowMs = 100, changedRegions = 0).runOcr)
        scheduler.requestFullScan()
        assertTrue(scheduler.decide(nowMs = 200, changedRegions = 0).fullScreen)
    }

    @Test
    fun `static screen backs off full scans after initial confirmation while changed regions trigger immediately`() {
        val scheduler = ScanScheduler(fullScanIntervalMs = 900, maxStaticFullScanIntervalMs = 5_000)
        // Initial read + 900ms confirmation
        assertTrue(scheduler.decide(nowMs = 0, changedRegions = 0).fullScreen)
        assertTrue(scheduler.decide(nowMs = 900, changedRegions = 0).fullScreen)

        // Now backed off (> 900ms): at 1800ms (900ms elapsed) it should skip
        assertFalse(scheduler.decide(nowMs = 1_800, changedRegions = 0).runOcr)
        // At 2700ms (1800ms elapsed) it runs the backed-off full scan
        assertTrue(scheduler.decide(nowMs = 2_700, changedRegions = 0).fullScreen)

        // Sudden game dialogue change triggers region OCR immediately
        val gamePlan = scheduler.decide(nowMs = 2_750, changedRegions = 1)
        assertTrue(gamePlan.runOcr)
        assertFalse(gamePlan.fullScreen)
    }

    @Test
    fun `game mode cools rejected moving regions`() {
        val scheduler = ScanScheduler(fullScanIntervalMs = 2_000)
        scheduler.setGameMode(true)
        assertTrue(scheduler.decide(nowMs = 0, changedRegions = 0).fullScreen)
        scheduler.reportRegionScan(nowMs = 100, recognizedTextCount = 0)
        val plan = scheduler.decide(nowMs = 500, changedRegions = 3)
        assertFalse(plan.runOcr)
        assertFalse(plan.fullScreen)
        assertFalse(scheduler.decide(nowMs = 1_500, changedRegions = 3).runOcr)
    }
}
