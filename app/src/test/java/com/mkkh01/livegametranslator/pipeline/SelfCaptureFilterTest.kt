package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.FloatRect
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import com.mkkh01.livegametranslator.overlay.PlacedLabel
import com.mkkh01.livegametranslator.overlay.ScreenMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfCaptureFilterTest {
    private val source = OcrTextBlock("Open the gate", Box(100, 100, 400, 160))
    private val label = PlacedLabel(
        trackId = 7,
        text = "افتح البوابة",
        rect = FloatRect(100f, 100f, 400f, 160f),
        originalRect = FloatRect(100f, 100f, 400f, 160f),
    )
    private val mapping = ScreenMapping(1_000, 1_000, 1_000, 1_000)

    @Test
    fun `repeated original source overlapping its translation is retained`() {
        val result = SelfCaptureFilter.filter(listOf(source), listOf(label), mapping, mapOf(7L to source.text))
        assertEquals(listOf(source), result.blocks)
        assertTrue(result.protectedTrackIds.isEmpty())
        assertEquals(0, result.excludedCount)
    }

    @Test
    fun `translated overlay OCR is excluded only inside its rendered position`() {
        val translated = source.copy(text = "افتح البوابة")
        val result = SelfCaptureFilter.filter(listOf(translated), listOf(label), mapping, mapOf(7L to source.text))
        assertTrue(result.blocks.isEmpty())
        assertEquals(setOf(7L), result.protectedTrackIds)
        assertEquals(1, result.excludedCount)

        val elsewhere = translated.copy(box = Box(600, 600, 900, 660))
        assertEquals(
            listOf(elsewhere),
            SelfCaptureFilter.filter(listOf(elsewhere), listOf(label), mapping, mapOf(7L to source.text)).blocks,
        )
    }

    @Test
    fun `translation identical to its source is not assumed to be overlay feedback`() {
        val sameTextLabel = label.copy(text = source.text)
        val result = SelfCaptureFilter.filter(
            listOf(source),
            listOf(sameTextLabel),
            mapping,
            mapOf(7L to source.text),
        )
        assertEquals(listOf(source), result.blocks)
        assertTrue(result.protectedTrackIds.isEmpty())
    }
}
