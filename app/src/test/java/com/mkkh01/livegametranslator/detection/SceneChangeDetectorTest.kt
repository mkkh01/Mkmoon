package com.mkkh01.livegametranslator.detection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneChangeDetectorTest {

    private fun frame(
        pixels: ByteArray,
        sourceWidth: Int = 16,
        sourceHeight: Int = 16,
    ) = LumaFrame(16, 16, sourceWidth, sourceHeight, 1, pixels)

    private fun solid(value: Int) = ByteArray(16 * 16) { value.toByte() }

    @Test
    fun `first frame only seeds the pixel baseline`() {
        assertFalse(SceneChangeDetector().isNewScene(frame(solid(30))))
    }

    @Test
    fun `static page and small character motion are not new scenes`() {
        val detector = SceneChangeDetector()
        val initial = solid(30)
        assertFalse(detector.isNewScene(frame(initial)))

        val movedCharacter = initial.copyOf()
        for (y in 2 until 6) for (x in 3 until 7) movedCharacter[y * 16 + x] = 220.toByte()
        assertFalse(detector.isNewScene(frame(movedCharacter)))
        assertFalse(detector.isNewScene(frame(initial)))
        assertFalse(detector.isNewScene(frame(initial)))
    }

    @Test
    fun `a small new dialogue panel is detected by OCR but is not a page transition`() {
        val detector = SceneChangeDetector()
        val initial = solid(30)
        detector.isNewScene(frame(initial))
        val dialogue = initial.copyOf()
        for (y in 8 until 13) for (x in 3 until 13) dialogue[y * 16 + x] = 210.toByte()

        assertFalse(detector.isNewScene(frame(dialogue)))
        assertFalse(detector.isNewScene(frame(dialogue)))
    }

    @Test
    fun `a broad stable pixel change is reported once as a new scene`() {
        val detector = SceneChangeDetector()
        val initial = ByteArray(16 * 16) { index ->
            if ((index / 16 + index % 16) % 2 == 0) 20.toByte() else 220.toByte()
        }
        assertFalse(detector.isNewScene(frame(initial)))
        val newPage = ByteArray(16 * 16) { index ->
            if ((index / 16 + index % 16) % 2 == 0) 220.toByte() else 20.toByte()
        }

        assertFalse(detector.isNewScene(frame(newPage)))
        assertTrue(detector.isNewScene(frame(newPage)))
        assertFalse(detector.isNewScene(frame(newPage)))
    }

    @Test
    fun `repeating localized background motion does not become a scene transition`() {
        val detector = SceneChangeDetector()
        val initial = solid(90)
        detector.isNewScene(frame(initial))
        repeat(8) { index ->
            val movingBackground = initial.copyOf()
            val left = if (index % 2 == 0) 1 else 5
            for (y in 2 until 7) for (x in left until left + 5) {
                movingBackground[y * 16 + x] = 170.toByte()
            }
            assertFalse(detector.isNewScene(frame(movingBackground)))
        }
    }

    @Test
    fun `captured content rotation starts a new scene`() {
        val detector = SceneChangeDetector()
        assertFalse(detector.isNewScene(frame(solid(30))))
        assertTrue(detector.isNewScene(frame(solid(30), sourceWidth = 24, sourceHeight = 16)))
    }

    @Test
    fun `reset seeds a fresh baseline`() {
        val detector = SceneChangeDetector()
        detector.isNewScene(frame(solid(30)))
        detector.reset()
        assertFalse(detector.isNewScene(frame(solid(220))))
    }
}
