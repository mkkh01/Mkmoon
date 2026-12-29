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
}
