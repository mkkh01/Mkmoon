package com.mkkh01.livegametranslator.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextNormalizerTest {

    @Test
    fun `collapses whitespace and trims`() {
        assertEquals("Hello brave world", TextNormalizer.normalize("  Hello   brave\n world \t"))
    }

    @Test
    fun `strips control characters`() {
        assertEquals("a b c", TextNormalizer.normalize("a\u0000b\u0007c"))
    }

    @Test
    fun `noise and numeric text are not translatable`() {
        assertFalse(TextNormalizer.isTranslatable("12"))
        assertFalse(TextNormalizer.isTranslatable("•••"))
        assertFalse(TextNormalizer.isTranslatable("A1_!"))
        assertTrue(TextNormalizer.isTranslatable("Continue the quest"))
    }

    @Test
    fun `isolated OCR letter fragments are rejected but acronyms and technical text remain`() {
        assertFalse(TextNormalizer.isTranslatable("%1A |h. I."))
        assertTrue(TextNormalizer.isTranslatable("FLC"))
        assertTrue(TextNormalizer.isTranslatable("2-input fuzzy controller"))
    }

    @Test
    fun `short useful game labels and words remain translatable`() {
        assertTrue(TextNormalizer.isTranslatable("OK"))
        assertTrue(TextNormalizer.isTranslatable("HP"))
        assertTrue(TextNormalizer.isTranslatable("LV 5"))
        assertTrue(TextNormalizer.isTranslatable("to"))
        assertTrue(TextNormalizer.isTranslatable("من"))
    }

    @Test
    fun `numbers do not make a label-like string useful by themselves`() {
        assertFalse(TextNormalizer.isTranslatable("999XP000000"))
        assertFalse(TextNormalizer.isTranslatable("!!!"))
    }

    @Test
    fun `sanitizer preserves meaningful numbers and removes symbol noise`() {
        assertEquals("Continue 123 quest", TextNormalizer.sanitizeForTranslation("  Continue 123 quest ••• "))
        assertEquals("", TextNormalizer.sanitizeForTranslation("••• 123"))
        assertEquals("", TextNormalizer.sanitizeForTranslation("\uFFFD\uFFFD"))
    }

    @Test
    fun `arabic text counts as letters`() {
        assertTrue(TextNormalizer.isTranslatable("مرحبا بالعالم"))
    }

    @Test
    fun `ocr noise is treated as the same text`() {
        assertTrue(TextNormalizer.isPracticallySame("Loading...", "Loading…"))
        assertTrue(TextNormalizer.isPracticallySame("Welcome to the city", "Welcome to the clty"))
    }

    @Test
    fun `different sentences are not the same text`() {
        assertFalse(TextNormalizer.isPracticallySame("Open the door", "Close the gate"))
    }

    @Test
    fun `similarity is bounded`() {
        assertEquals(1f, TextNormalizer.similarity("abc", "abc"), 0.001f)
        assertEquals(0f, TextNormalizer.similarity("", "abc"), 0.001f)
        assertTrue(TextNormalizer.similarity("abcd", "abce") in 0.5f..1f)
    }

    @Test
    fun `random latin and numeric OCR fragments are implausible`() {
        assertFalse(TextNormalizer.isPlausibleLanguageText("X7 2A !!"))
        assertFalse(TextNormalizer.isPlausibleLanguageText("L0 0R M"))
        assertTrue(TextNormalizer.isPlausibleLanguageText("Level 12"))
        assertTrue(TextNormalizer.isPlausibleLanguageText("HP 99"))
    }

    @Test
    fun `valid short game words and names pass without confidence`() {
        listOf("New", "Run", "Use", "LVL", "Riven", "Zxq").forEach { text ->
            assertTrue("$text should be accepted as a translation candidate", TextNormalizer.isPlausibleLanguageText(text))
            assertEquals(null, TextNormalizer.translationRejectionReason(text, confidence = null))
        }
    }

    @Test
    fun `low confidence is rejected but missing confidence is not`() {
        assertEquals("confidence", TextNormalizer.translationRejectionReason("Start", confidence = 0.2f))
        assertEquals(null, TextNormalizer.translationRejectionReason("Start", confidence = null))
    }
}
