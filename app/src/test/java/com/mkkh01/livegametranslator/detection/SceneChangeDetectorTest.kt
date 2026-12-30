package com.mkkh01.livegametranslator.detection

import com.mkkh01.livegametranslator.core.model.Box
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneChangeDetectorTest {

    private val pageTop = listOf(Box(100, 200, 980, 1400))
    private val pageBottom = listOf(Box(100, 1400, 980, 2300))

    @Test
    fun `first frame only seeds the baseline`() {
        val detector = SceneChangeDetector()
        assertFalse(detector.isNewScene(pageTop, 1080, 2400))
    }

    @Test
    fun `the same screen is not a new scene on every scan`() {
        val detector = SceneChangeDetector()
        detector.isNewScene(pageTop, 1080, 2400)
        for (i in 1..5) {
            assertFalse("scan $i must stay on the same screen", detector.isNewScene(pageTop, 1080, 2400))
        }
    }

    @Test
    fun `a page turn is a new scene`() {
        val detector = SceneChangeDetector()
        detector.isNewScene(pageTop, 1080, 2400)
        assertTrue(detector.isNewScene(pageBottom, 1080, 2400))
    }

    @Test
    fun `a small scroll is not a new scene`() {
        val detector = SceneChangeDetector()
        detector.isNewScene(pageTop, 1080, 2400)
        val shifted = listOf(Box(100, 240, 980, 1440))
        assertFalse(detector.isNewScene(shifted, 1080, 2400))
    }

    @Test
    fun `a zoom that moves most of the text is a new scene`() {
        val detector = SceneChangeDetector()
        detector.isNewScene(pageTop, 1080, 2400)
        val zoomed = listOf(Box(100, 200, 400, 500))
        assertTrue(detector.isNewScene(zoomed, 1080, 2400))
    }

    @Test
    fun `overlapping regions cannot fake a new scene`() {
        val detector = SceneChangeDetector()
        val overlapping = listOf(Box(0, 0, 1080, 200), Box(0, 0, 1080, 200), Box(0, 0, 1080, 200))
        detector.isNewScene(overlapping, 1080, 2340)
        assertFalse(detector.isNewScene(overlapping, 1080, 2340))
    }

    @Test
    fun `many regions appearing at once are a new scene`() {
        val detector = SceneChangeDetector()
        detector.isNewScene(listOf(Box(100, 200, 980, 1400)), 1080, 2400)
        val dense = (0 until 9).map { Box(0, it * 100, 300, it * 100 + 60) }
        assertTrue(detector.isNewScene(dense, 1080, 2400))
    }

    @Test
    fun `an empty change list is not a new scene and keeps the baseline`() {
        val detector = SceneChangeDetector()
        detector.isNewScene(pageTop, 1080, 2400)
        assertFalse(detector.isNewScene(emptyList(), 1080, 2400))
        assertFalse(detector.isNewScene(pageTop, 1080, 2400))
    }

    @Test
    fun `reset starts over from a fresh baseline`() {
        val detector = SceneChangeDetector()
        detector.isNewScene(pageTop, 1080, 2400)
        detector.reset()
        assertFalse(detector.isNewScene(pageBottom, 1080, 2400))
    }
}
