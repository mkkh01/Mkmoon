package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test for the 1.0.1 fix: a still screen must keep feeding the analyzer with the last
 * known text, otherwise nothing is ever translated.
 */
class ObservationCacheTest {

    private fun block(
        text: String,
        box: Box = Box(0, 0, 100, 20),
    ) = OcrTextBlock(text = text, box = box)

    @Test
    fun `changed frame replaces the cache`() {
        val cache = ObservationCache()
        val first = listOf(block("Hello"))
        assertEquals(first, cache.apply(OcrScanResult.FullSuccess(first)))
    }

    @Test
    fun `unchanged frame re-uses the last blocks`() {
        val cache = ObservationCache()
        cache.apply(OcrScanResult.FullSuccess(listOf(block("Hello"))))

        val still = cache.snapshot()

        assertEquals(1, still.size)
        assertEquals("Hello", still.first().text)
    }

    @Test
    fun `changed frame with no text clears the cache`() {
        val cache = ObservationCache()
        cache.apply(OcrScanResult.FullSuccess(listOf(block("Hello"))))

        val after = cache.apply(OcrScanResult.FullSuccess(emptyList()))

        assertTrue(after.isEmpty())
        assertEquals(0, cache.size)
    }

    @Test
    fun `clear drops everything`() {
        val cache = ObservationCache()
        cache.apply(OcrScanResult.FullSuccess(listOf(block("Hello"))))
        cache.clear()
        assertTrue(cache.snapshot().isEmpty())
    }

    @Test
    fun `partial scan replaces only observations in scanned areas`() {
        val cache = ObservationCache()
        cache.apply(
            OcrScanResult.FullSuccess(
                listOf(
                    block("Left text", Box(0, 0, 80, 20)),
                    block("Right text", Box(200, 0, 280, 20)),
                ),
            ),
        )

        val result = cache.apply(
            OcrScanResult.PartialSuccess(
                regions = listOf(Box(0, 0, 100, 100)),
                blocks = listOf(block("Updated left text", Box(0, 0, 90, 20))),
            ),
        )

        assertEquals(listOf("Right text", "Updated left text"), result.map { it.text })
    }

    @Test
    fun `failed scan preserves the last successful observations`() {
        val cache = ObservationCache()
        val previous = listOf(block("Last good result"))
        cache.apply(OcrScanResult.FullSuccess(previous))

        val after = cache.apply(OcrScanResult.Failure(OcrScanResult.Mode.FULL, "recognizer unavailable"))

        assertEquals(previous, after)
        assertEquals(OcrScanResult.Mode.FULL, cache.failure?.mode)
        assertEquals("recognizer unavailable", cache.failure?.reason)
        assertFalse(after.isEmpty())
    }

    @Test
    fun `a successful scan clears the previous failure`() {
        val cache = ObservationCache()
        cache.apply(OcrScanResult.Failure(OcrScanResult.Mode.PARTIAL, "temporary"))
        cache.apply(OcrScanResult.FullSuccess(emptyList()))
        assertNull(cache.failure)
    }

    @Test
    fun `partial scan with truncated fragment does not replace full paragraph`() {
        val cache = ObservationCache()
        val fullParagraph = block(
            "This is a complete paragraph from a book page that should not be replaced by a fragment.",
            Box(40, 100, 900, 300),
        )
        cache.apply(OcrScanResult.FullSuccess(listOf(fullParagraph)))

        val after = cache.apply(
            OcrScanResult.PartialSuccess(
                regions = listOf(Box(40, 100, 300, 160)),
                blocks = listOf(block("This is a complete", Box(40, 100, 300, 140))),
            ),
        )

        assertEquals(1, after.size)
        assertEquals(fullParagraph.text, after.first().text)
    }

    @Test
    fun `single incomplete full scan does not replace full paragraph with truncated text`() {
        val cache = ObservationCache()
        val fullParagraph = block(
            "The quick brown fox jumps over the lazy dog across the quiet meadow.",
            Box(40, 100, 900, 260),
        )
        cache.apply(OcrScanResult.FullSuccess(listOf(fullParagraph)))

        val after = cache.apply(
            OcrScanResult.FullSuccess(
                listOf(block("The quick brown fox", Box(40, 100, 500, 140))),
            ),
        )

        assertEquals(1, after.size)
        assertEquals(fullParagraph.text, after.first().text)
    }
}
