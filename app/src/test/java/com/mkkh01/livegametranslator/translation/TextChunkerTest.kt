package com.mkkh01.livegametranslator.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextChunkerTest {

    @Test
    fun `short text is a single chunk`() {
        assertEquals(listOf("Hello world."), TextChunker.chunk("Hello world.", 900))
    }

    @Test
    fun `blank text produces no chunks`() {
        assertTrue(TextChunker.chunk("   ").isEmpty())
    }

    @Test
    fun `long text is split on sentence boundaries without losing words`() {
        val paragraph = (1..20).joinToString(" ") { "This is sentence number $it of the report." }
        val chunks = TextChunker.chunk(paragraph, 120)
        assertTrue("expected several chunks", chunks.size > 1)
        chunks.forEach { assertTrue("chunk too long: ${it.length}", it.length <= 120) }
        val originalWords = paragraph.split(' ').size
        val chunkWords = chunks.sumOf { it.split(' ').size }
        assertEquals(originalWords, chunkWords)
    }

    @Test
    fun `a single very long sentence is split on words`() {
        val sentence = "word ".repeat(400).trim()
        val chunks = TextChunker.chunk(sentence, 100)
        assertTrue(chunks.size > 1)
        chunks.forEach { assertTrue(it.length <= 100) }
        assertEquals(400, chunks.sumOf { it.split(' ').size })
    }
}
