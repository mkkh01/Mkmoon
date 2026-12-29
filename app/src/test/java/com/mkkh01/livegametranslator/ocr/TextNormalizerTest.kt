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
    fun `short or numeric text is not translatable`() {
        assertFalse(TextNormalizer.isTranslatable("12"))
        assertFalse(TextNormalizer.isTranslatable("ok"))
        assertFalse(TextNormalizer.isTranslatable("•••"))
        assertTrue(TextNormalizer.isTranslatable("Continue the quest"))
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
}
