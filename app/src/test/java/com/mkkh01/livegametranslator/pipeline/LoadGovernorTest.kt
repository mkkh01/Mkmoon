package com.mkkh01.livegametranslator.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The governor is the answer to "the app freezes when a game opens": when an OCR pass takes too
 * long or translations queue up, the analysis rate must drop by itself.
 */
class LoadGovernorTest {

    @Test
    fun `starts at the initial interval`() {
        val governor = LoadGovernor(initialIntervalMs = 280)
        assertEquals(280L, governor.recommendedIntervalMs())
    }

    @Test
    fun `a slow ocr pass slows the pipeline down`() {
        val governor = LoadGovernor()
        val before = governor.recommendedIntervalMs()
        governor.report(ocrMs = 1_200, backlog = 0)
        assertTrue(governor.recommendedIntervalMs() > before)
    }

    @Test
    fun `a translation backlog slows the pipeline down`() {
        val governor = LoadGovernor()
        val before = governor.recommendedIntervalMs()
        governor.report(ocrMs = 50, backlog = 30)
        assertTrue(governor.recommendedIntervalMs() > before)
    }

    @Test
    fun `a fast idle pipeline speeds back up but never below the floor`() {
        val governor = LoadGovernor(minIntervalMs = 200)
        governor.report(ocrMs = 100, backlog = 0)
        assertTrue(governor.recommendedIntervalMs() < 280)
        repeat(50) { governor.report(ocrMs = 100, backlog = 0) }
        assertEquals(200L, governor.recommendedIntervalMs())
    }

    @Test
    fun `the interval never exceeds the ceiling`() {
        val governor = LoadGovernor(maxIntervalMs = 900)
        repeat(50) { governor.report(ocrMs = 3_000, backlog = 100) }
        assertEquals(900L, governor.recommendedIntervalMs())
    }
}
