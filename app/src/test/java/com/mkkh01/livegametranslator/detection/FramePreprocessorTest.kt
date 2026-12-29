package com.mkkh01.livegametranslator.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FramePreprocessorTest {

    @Test
    fun `downscales frame to the requested factor`() {
        val width = 40
        val height = 20
        val pixels = IntArray(width * height) { 0xFFFFFFFF.toInt() }

        val frame = FramePreprocessor.toLuma(pixels, width, height, scale = 4)

        assertEquals(10, frame.width)
        assertEquals(5, frame.height)
        assertEquals(width, frame.sourceWidth)
        assertEquals(height, frame.sourceHeight)
        assertEquals(4, frame.scale)
        assertEquals(50, frame.pixels.size)
    }

    @Test
    fun `white pixels produce maximum luminance`() {
        val frame = FramePreprocessor.toLuma(IntArray(16) { 0xFFFFFFFF.toInt() }, 4, 4, 1)
        assertTrue(frame.pixels.all { (it.toInt() and 0xFF) >= 250 })
    }

    @Test
    fun `black pixels produce zero luminance`() {
        val frame = FramePreprocessor.toLuma(IntArray(16) { 0xFF000000.toInt() }, 4, 4, 1)
        assertTrue(frame.pixels.all { (it.toInt() and 0xFF) == 0 })
    }

    @Test
    fun `reuses the provided buffer when the size matches`() {
        val buffer = ByteArray(4)
        val frame = FramePreprocessor.toLuma(IntArray(16), 4, 4, 2, reuse = buffer)
        assertTrue(frame.pixels === buffer)
    }
}
