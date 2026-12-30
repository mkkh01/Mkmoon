package com.mkkh01.livegametranslator.core.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRingBufferTest {

    @Test
    fun `keeps the most recent lines when the capacity is exceeded`() {
        val buffer = LogRingBuffer(capacity = 3)
        buffer.add("a"); buffer.add("b"); buffer.add("c"); buffer.add("d")
        assertEquals(listOf("b", "c", "d"), buffer.snapshot())
        assertEquals(3, buffer.size())
    }

    @Test
    fun `tail returns the last n lines in order`() {
        val buffer = LogRingBuffer(capacity = 10)
        for (i in 1..5) buffer.add("line$i")
        assertEquals(listOf("line3", "line4", "line5"), buffer.tail(3))
        assertEquals(listOf("line1", "line2", "line3", "line4", "line5"), buffer.tail(10))
    }

    @Test
    fun `tail clamps to the available lines`() {
        val buffer = LogRingBuffer(capacity = 10)
        buffer.add("only")
        assertEquals(listOf("only"), buffer.tail(99))
    }

    @Test
    fun `clear empties the buffer`() {
        val buffer = LogRingBuffer(capacity = 2)
        buffer.add("a"); buffer.add("b")
        buffer.clear()
        assertTrue(buffer.snapshot().isEmpty())
    }

    @Test
    fun `threads can write concurrently without losing the bound`() {
        val buffer = LogRingBuffer(capacity = 100)
        val threads = (1..8).map { t ->
            Thread { for (i in 1..50) buffer.add("t$t-$i") }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(100, buffer.size())
    }
}
