package com.mkkh01.livegametranslator.detection

import com.mkkh01.livegametranslator.core.model.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangeDetectorTest {

    private val width = 64
    private val height = 64

    private fun frame(
        fill: Int = 0,
        block: ((x: Int, y: Int) -> Int)? = null,
    ): LumaFrame {
        val pixels = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val value = block?.invoke(x, y) ?: fill
                pixels[y * width + x] = value.toByte()
            }
        }
        return LumaFrame(
            width = width,
            height = height,
            sourceWidth = width * 2,
            sourceHeight = height * 2,
            scale = 2,
            pixels = pixels,
        )
    }

    @Test
    fun `first frame returns the full frame`() {
        val detector = ChangeDetector()
        val regions = detector.detect(frame())
        assertEquals(1, regions.size)
        assertEquals(Box(0, 0, width * 2, height * 2), regions.first())
    }

    @Test
    fun `identical frames produce no regions`() {
        val detector = ChangeDetector()
        detector.detect(frame())
        val regions = detector.detect(frame())
        assertTrue(regions.isEmpty())
    }

    @Test
    fun `changed dialogue area is detected and mapped to source coordinates`() {
        val detector = ChangeDetector()
        detector.detect(frame())
        val changed = frame(block = { x, y -> if (x in 16..47 && y in 16..31) 200 else 0 })

        val regions = detector.detect(changed)

        assertTrue(regions.isNotEmpty())
        val region = regions.first()
        // Changed block starts at 16*scale = 32 source pixels
        assertTrue(region.left <= 32 + 8)
        assertTrue(region.top <= 32 + 8)
        assertTrue(region.right >= 47 * 2 - 8)
    }

    @Test
    fun `tiny changes below the minimum area are ignored`() {
        val detector = ChangeDetector(
            ChangeDetectionConfig(minRegionAreaRatio = 0.2f, tileSize = 4, mergeRadiusTiles = 0),
        )
        detector.detect(frame())
        val tiny = frame(block = { x, y -> if (x in 4..5 && y in 4..5) 200 else 0 })
        assertTrue(detector.detect(tiny).isEmpty())
    }

    @Test
    fun `reset forces a full frame analysis again`() {
        val detector = ChangeDetector()
        detector.detect(frame())
        detector.detect(frame())
        detector.reset()
        assertEquals(1, detector.detect(frame()).size)
    }

    @Test
    fun `size change triggers full frame analysis`() {
        val detector = ChangeDetector()
        detector.detect(frame())
        val rotatedWidth = 32
        val rotatedHeight = 48
        val rotated = LumaFrame(
            width = rotatedWidth,
            height = rotatedHeight,
            sourceWidth = rotatedWidth * 2,
            sourceHeight = rotatedHeight * 2,
            scale = 2,
            pixels = ByteArray(rotatedWidth * rotatedHeight),
        )
        assertEquals(1, detector.detect(rotated).size)
    }
}
