package com.mkkh01.livegametranslator.detection

import com.mkkh01.livegametranslator.core.model.Box
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneChangeDetectorTest {

    @Test
    fun `a small dialogue change is not a new scene`() {
        val regions = listOf(Box(100, 1600, 980, 1700))
        assertFalse(SceneChangeDetector.isNewScene(regions, 1080, 2340))
    }

    @Test
    fun `a page turn is a new scene`() {
        val regions = listOf(Box(0, 0, 1080, 1600))
        assertTrue(SceneChangeDetector.isNewScene(regions, 1080, 2340))
    }

    @Test
    fun `many scattered changes are a new scene`() {
        val regions = (0 until 9).map { Box(0, it * 100, 300, it * 100 + 60) }
        assertTrue(SceneChangeDetector.isNewScene(regions, 1080, 2340))
    }

    @Test
    fun `overlapping regions cannot fake a new scene`() {
        val regions = listOf(Box(0, 0, 1080, 200), Box(0, 0, 1080, 200), Box(0, 0, 1080, 200))
        assertFalse(SceneChangeDetector.isNewScene(regions, 1080, 2340))
    }

    @Test
    fun `an empty change list is not a new scene`() {
        assertFalse(SceneChangeDetector.isNewScene(emptyList(), 1080, 2340))
    }
}
