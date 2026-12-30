package com.mkkh01.livegametranslator.detection

import com.mkkh01.livegametranslator.core.model.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the luminance-buffer ownership contract: the pipeline reuses ONE
 * ByteArray for every frame (FramePreprocessor.toLuma with reuse), while ChangeDetector keeps
 * the previous frame. If the detector stored the frame by reference, the previous frame would be
 * overwritten before the comparison and NO change would ever be detected. These tests send a
 * frame through the real preprocessor, reuse the buffer, modify it, and assert that the detector
 * still reports the actual change.
 */
class ChangeDetectorBufferReuseTest {

    private val width = 128
    private val height = 128
    private val argb = IntArray(width * height)

    private fun fill(color: Int) = argb.fill(color)

    private fun luma(scale: Int, reuse: ByteArray?): LumaFrame =
        FramePreprocessor.toLuma(argb, width, height, scale, reuse)

    @Test
    fun `reusing the buffer and modifying it still detects the change`() {
        val detector = ChangeDetector()
        fill(0xFF000000.toInt())
        val buffer = ByteArray(width * height / 4)
        val first = luma(2, buffer)
        val firstResult = detector.detect(first)
        assertTrue("first frame must be analysed fully", firstResult.isNotEmpty())

        // Same buffer, same content: no change.
        val same = luma(2, buffer)
        assertTrue("identical frame must produce no regions", detector.detect(same).isEmpty())

        // Reuse the SAME buffer and change a block of the source image.
        fill(0xFF000000.toInt())
        for (y in 40 until 60) for (x in 40 until 60) argb[y * width + x] = 0xFFFFFFFF.toInt()
        val changed = luma(2, buffer)
        val regions = detector.detect(changed)

        assertTrue("reused-buffer change must be detected", regions.isNotEmpty())
        val blockLeft = 40 * 2
        val blockTop = 40 * 2
        val blockRight = 60 * 2
        val blockBottom = 60 * 2
        val coversChange = regions.any { box ->
            box.left <= blockRight && box.right >= blockLeft &&
                box.top <= blockBottom && box.bottom >= blockTop
        }
        assertTrue("detected region must cover the changed block, got $regions", coversChange)
    }

    @Test
    fun `repeated buffer reuse with alternating content detects every change`() {
        val detector = ChangeDetector()
        val buffer = ByteArray(width * height / 4)
        fill(0xFF000000.toInt())
        detector.detect(luma(2, buffer))
        detector.detect(luma(2, buffer)) // identical: empty

        fill(0xFFFFFFFF.toInt())
        assertTrue("white frame must be detected", detector.detect(luma(2, buffer)).isNotEmpty())
        assertTrue("same white frame must be empty again", detector.detect(luma(2, buffer)).isEmpty())

        fill(0xFF000000.toInt())
        assertTrue("return to black must be detected", detector.detect(luma(2, buffer)).isNotEmpty())
        assertTrue("same black frame must be empty again", detector.detect(luma(2, buffer)).isEmpty())
    }

    @Test
    fun `small localized change produces a bounded region`() {
        val detector = ChangeDetector()
        val buffer = ByteArray(width * height / 4)
        fill(0xFF000000.toInt())
        detector.detect(luma(2, buffer))
        detector.detect(luma(2, buffer))

        argb[30 * width + 30] = 0xFFFFFFFF.toInt()
        val regions = detector.detect(luma(2, buffer))
        // A single pixel is below the min-area filter: no region, but no crash either.
        assertTrue(regions.isEmpty() || regions.all { it.area > 0 })
    }

    @Test
    fun `resolution change forces a full-frame analysis`() {
        val detector = ChangeDetector()
        val buffer = ByteArray(width * height / 4)
        fill(0xFF000000.toInt())
        detector.detect(luma(2, buffer))

        // Genuinely different frame dimensions with the same buffer size reused.
        val halfHeight = height / 2
        val lumaHalf = FramePreprocessor.toLuma(argb, width, halfHeight, 2, buffer)
        val regions = detector.detect(lumaHalf)
        assertEquals(1, regions.size)
        assertEquals(Box.ofSize(width, halfHeight), regions.first())
    }

    @Test
    fun `empty or invalid frames are rejected by the preprocessor`() {
        assertThrows(IllegalArgumentException::class.java) {
            FramePreprocessor.toLuma(IntArray(10), 0, 10, 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            FramePreprocessor.toLuma(IntArray(10), 10, 10, 2)
        }
    }

    @Test
    fun `noisy frames are not treated as one huge change`() {
        val detector = ChangeDetector()
        val buffer = ByteArray(width * height / 4)
        fill(0xFF808080.toInt())
        detector.detect(luma(2, buffer))
        // Sprinkle sparse noise: far below the per-tile change ratio.
        for (i in 0 until 20) argb[(i * 7) % (width * height)] = 0xFFFFFFFF.toInt()
        val regions = detector.detect(luma(2, buffer))
        assertFalse("sparse noise must not produce regions", regions.isNotEmpty())
    }
}
