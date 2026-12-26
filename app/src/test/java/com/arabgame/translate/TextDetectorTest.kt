package com.arabgame.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextDetectorTest {

    @Test
    fun separateHorizontalButtonsStaySeparate() {
        val play = OcrLine("PLAY", left = 100, top = 500, right = 260, bottom = 550, blockIndex = 0)
        val settings = OcrLine("SETTINGS", left = 700, top = 502, right = 940, bottom = 552, blockIndex = 1)
        val blocks = TextDetector.groupLines(listOf(play, settings))
        assertEquals(2, blocks.size)
        assertEquals("PLAY", blocks[0].text)
        assertEquals("SETTINGS", blocks[1].text)
    }

    @Test
    fun multiLineDialogueMergesEvenWithSideHudText() {
        val l1 = OcrLine("Welcome to the", left = 150, top = 700, right = 600, bottom = 740, blockIndex = 0)
        val hud = OcrLine("LEVEL", left = 860, top = 705, right = 980, bottom = 742, blockIndex = 1)
        val l2 = OcrLine("dark forest hero", left = 152, top = 748, right = 620, bottom = 788, blockIndex = 0)

        val blocks = TextDetector.groupLines(listOf(l1, hud, l2))
        assertEquals(2, blocks.size)
        val dialogue = blocks.first { it.text.contains("Welcome") }
        assertEquals("Welcome to the dark forest hero", dialogue.text)
        assertEquals(150, dialogue.left)
        assertEquals(700, dialogue.top)
        assertEquals(620, dialogue.right)
        assertEquals(788, dialogue.bottom)
    }

    @Test
    fun smallGameTextIsAcceptedAndNoiseFiltered() {
        assertTrue(TextDetector.isRelevantText("Press Start", widthPx = 100, heightPx = 14, targetLang = "ar"))
        assertTrue(TextDetector.isRelevantText("OK", widthPx = 28, heightPx = 14, targetLang = "ar"))
        assertFalse(TextDetector.isRelevantText("12:45", widthPx = 100, heightPx = 30, targetLang = "ar"))
        assertFalse(TextDetector.isRelevantText("99999", widthPx = 120, heightPx = 30, targetLang = "ar"))
        assertFalse(TextDetector.isRelevantText("|||--", widthPx = 100, heightPx = 30, targetLang = "ar"))
        assertFalse(TextDetector.isRelevantText("مرحبا بك", widthPx = 160, heightPx = 30, targetLang = "ar"))
        assertFalse(TextDetector.isRelevantText("Too Tiny", widthPx = 60, heightPx = 8, targetLang = "ar"))
    }

    @Test
    fun scaleRectMapsOcrCoordinatesBackToScreen() {
        val scaled = TextDetector.scaleRect(
            rect = OcrRect(100, 200, 300, 250),
            srcWidth = 800,
            srcHeight = 1600,
            dstWidth = 1080,
            dstHeight = 2160
        )
        assertEquals(135, scaled.left)
        assertEquals(270, scaled.top)
        assertEquals(405, scaled.right)
        assertEquals(337, scaled.bottom)
    }

    @Test
    fun similarityDeduplicatesMinorOcrJitter() {
        assertTrue(TextDetector.isSimilarKey("Press Start!", "press start"))
        assertTrue(TextDetector.isSimilarKey("Collect 10 coins in the cave", "Collect 10 coins in the cave."))
        assertFalse(TextDetector.isSimilarKey("Play Game", "Settings Menu"))
    }

    @Test
    fun stackedMenuButtonsStaySeparate() {
        val play = OcrLine("PLAY", left = 400, top = 500, right = 600, bottom = 550, blockIndex = 0)
        val shop = OcrLine("SHOP", left = 400, top = 590, right = 600, bottom = 640, blockIndex = 1)
        val settings = OcrLine("SETTINGS", left = 370, top = 680, right = 630, bottom = 730, blockIndex = 2)
        val blocks = TextDetector.groupLines(listOf(play, shop, settings))
        assertEquals(3, blocks.size)
        assertEquals("PLAY", blocks[0].text)
        assertEquals("SHOP", blocks[1].text)
        assertEquals("SETTINGS", blocks[2].text)
    }

    @Test
    fun normalizeKeyStripsTrailingPunctuationJitter() {
        assertEquals(TextDetector.normalizeKey("Press Start"), TextDetector.normalizeKey("Press Start..."))
        assertEquals(TextDetector.normalizeKey("Continue"), TextDetector.normalizeKey("CONTINUE!"))
    }
}
