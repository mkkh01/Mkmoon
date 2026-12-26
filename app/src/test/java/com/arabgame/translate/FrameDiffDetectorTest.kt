package com.arabgame.translate

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameDiffDetectorTest {

    private fun solidSignature(color: Int, w: Int = 1080, h: Int = 2340): FrameSignature {
        return FrameDiffDetector.sampleSignature(w, h) { _, _ -> color }
    }

    @Test
    fun identicalFramesAreUnchanged() {
        val a = solidSignature(0xFF202020.toInt())
        val b = solidSignature(0xFF202020.toInt())
        val res = FrameDiffDetector.compare(a, b)
        assertEquals(FrameChangeKind.UNCHANGED, res.kind)
        assertEquals(0f, res.changedRatio, 0.0001f)
    }

    @Test
    fun changeStrictlyInsideOverlayMaskIsIgnored() {
        val baseColor = 0xFF101010.toInt()
        val overlayColor = 0xFFFFFFFF.toInt()
        val overlayRect = OcrRect(left = 200, top = 800, right = 880, bottom = 1050)

        val before = FrameDiffDetector.sampleSignature(1080, 2340) { _, _ -> baseColor }
        val after = FrameDiffDetector.sampleSignature(1080, 2340) { x, y ->
            if (x in overlayRect.left..overlayRect.right && y in overlayRect.top..overlayRect.bottom) {
                overlayColor
            } else {
                baseColor
            }
        }

        val unmasked = FrameDiffDetector.compare(before, after, emptyList())
        assertEquals(FrameChangeKind.PARTIAL_CHANGE, unmasked.kind)

        val masked = FrameDiffDetector.compare(before, after, listOf(overlayRect))
        assertEquals(FrameChangeKind.UNCHANGED, masked.kind)
    }

    @Test
    fun changeOutsideOverlayTriggersDetection() {
        val base = solidSignature(0xFF101010.toInt())
        val overlayRect = OcrRect(left = 100, top = 100, right = 300, bottom = 200)
        val after = FrameDiffDetector.sampleSignature(1080, 2340) { _, y ->
            if (y > 1400) 0xFFEEEEEE.toInt() else 0xFF101010.toInt()
        }
        val res = FrameDiffDetector.compare(base, after, listOf(overlayRect))
        assertEquals(FrameChangeKind.SCENE_CHANGE, res.kind)
    }

    @Test
    fun changeInsideMaskDetectedWhenEnabledForTranslucentOverlay() {
        val baseColor = 0xFF181818.toInt()
        val shiftedColor = 0xFF383838.toInt()
        val overlayRect = OcrRect(left = 100, top = 900, right = 980, bottom = 1350)

        val before = FrameDiffDetector.sampleSignature(1080, 2340) { _, _ -> baseColor }
        val after = FrameDiffDetector.sampleSignature(1080, 2340) { x, y ->
            if (x in overlayRect.left..overlayRect.right && y in overlayRect.top..overlayRect.bottom) {
                shiftedColor
            } else {
                baseColor
            }
        }

        val ignored = FrameDiffDetector.compare(before, after, listOf(overlayRect), detectInsideMaskChange = false)
        assertEquals(FrameChangeKind.UNCHANGED, ignored.kind)

        val detected = FrameDiffDetector.compare(before, after, listOf(overlayRect), detectInsideMaskChange = true)
        assertEquals(FrameChangeKind.PARTIAL_CHANGE, detected.kind)
    }
}
