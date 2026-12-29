package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test for the 1.0.1 fix: a still screen must keep feeding the analyzer with the last
 * known text, otherwise nothing is ever translated.
 */
class ObservationCacheTest {

    private fun block(text: String) = OcrTextBlock(text = text, box = Box(0, 0, 100, 20))

    @Test
    fun `changed frame replaces the cache`() {
        val cache = ObservationCache()
        val first = listOf(block("Hello"))
        assertEquals(first, cache.onAnalyzed(regionsChanged = true, blocks = first))
    }

    @Test
    fun `unchanged frame re-uses the last blocks`() {
        val cache = ObservationCache()
        cache.onAnalyzed(regionsChanged = true, blocks = listOf(block("Hello")))

        val still = cache.onAnalyzed(regionsChanged = false, blocks = emptyList())

        assertEquals(1, still.size)
        assertEquals("Hello", still.first().text)
    }

    @Test
    fun `changed frame with no text clears the cache`() {
        val cache = ObservationCache()
        cache.onAnalyzed(regionsChanged = true, blocks = listOf(block("Hello")))

        val after = cache.onAnalyzed(regionsChanged = true, blocks = emptyList())

        assertTrue(after.isEmpty())
        assertEquals(0, cache.size)
    }

    @Test
    fun `clear drops everything`() {
        val cache = ObservationCache()
        cache.onAnalyzed(regionsChanged = true, blocks = listOf(block("Hello")))
        cache.clear()
        assertTrue(cache.onAnalyzed(regionsChanged = false, emptyList()).isEmpty())
    }
}
