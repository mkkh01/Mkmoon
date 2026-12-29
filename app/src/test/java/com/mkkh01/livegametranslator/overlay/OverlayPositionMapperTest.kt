package com.mkkh01.livegametranslator.overlay

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.data.OverlayPositionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayPositionMapperTest {

    private val mapping = ScreenMapping(
        captureWidth = 540,
        captureHeight = 1170,
        screenWidth = 1080,
        screenHeight = 2340,
    )

    @Test
    fun `capture coordinates are scaled by two`() {
        val rect = OverlayPositionMapper.mapBox(Box(100, 200, 300, 400), mapping)
        assertEquals(200f, rect.left, 0.01f)
        assertEquals(400f, rect.top, 0.01f)
        assertEquals(600f, rect.right, 0.01f)
        assertEquals(800f, rect.bottom, 0.01f)
    }

    @Test
    fun `label is placed over the original text`() {
        val placed = OverlayPositionMapper.place(
            labels = listOf(LabelRequest(1, "مرحبا", Box(100, 800, 400, 860))),
            mapping = mapping,
            config = OverlayLayoutConfig(positionMode = OverlayPositionMode.AT_TEXT),
        ).first()

        assertTrue(placed.rect.centerX in 400f..600f)
        assertTrue(placed.rect.centerY in 1550f..1780f)
    }

    @Test
    fun `label never leaves the screen`() {
        val placed = OverlayPositionMapper.place(
            labels = listOf(LabelRequest(1, "مرحبا", Box(0, 0, 20, 20))),
            mapping = mapping,
            config = OverlayLayoutConfig(positionMode = OverlayPositionMode.AT_TEXT),
        ).first()

        assertTrue(placed.rect.left >= 0f)
        assertTrue(placed.rect.top >= 0f)
        assertTrue(placed.rect.right <= mapping.screenWidth)
        assertTrue(placed.rect.bottom <= mapping.screenHeight)
    }

    @Test
    fun `top center mode stacks labels without overlapping`() {
        val placed = OverlayPositionMapper.place(
            labels = listOf(
                LabelRequest(1, "أول", Box(100, 200, 300, 260)),
                LabelRequest(2, "ثاني", Box(100, 400, 300, 460)),
            ),
            mapping = mapping,
            config = OverlayLayoutConfig(positionMode = OverlayPositionMode.TOP_CENTER),
        )

        assertEquals(2, placed.size)
        assertTrue(placed[0].rect.bottom <= placed[1].rect.top)
    }

    @Test
    fun `insets are respected`() {
        val placed = OverlayPositionMapper.place(
            labels = listOf(LabelRequest(1, "نص", Box(0, 0, 10, 10))),
            mapping = mapping,
            config = OverlayLayoutConfig(positionMode = OverlayPositionMode.AT_TEXT),
            insetTopPx = 120f,
        ).first()

        assertTrue(placed.rect.top >= 120f)
    }

    @Test
    fun `empty input produces no labels`() {
        assertTrue(OverlayPositionMapper.place(emptyList(), mapping).isEmpty())
    }

    @Test
    fun `at-text placement covers the english box exactly`() {
        val box = Box(100, 800, 400, 860)
        val placed = OverlayPositionMapper.place(
            labels = listOf(LabelRequest(7, "طريقة التحكم", box)),
            mapping = mapping,
            config = OverlayLayoutConfig(positionMode = OverlayPositionMode.AT_TEXT),
        ).first()
        // Screen space: left 200, top 1600, right 800 (height may only grow downwards).
        assertEquals(200f, placed.rect.left, 0.5f)
        assertEquals(1600f, placed.rect.top, 0.5f)
        assertEquals(800f, placed.rect.right, 0.5f)
    }

    @Test
    fun `overlapping translations are dropped instead of stacked`() {
        val placed = OverlayPositionMapper.place(
            labels = listOf(
                LabelRequest(1, "الأولى", Box(100, 800, 400, 860)),
                LabelRequest(2, "الثانية", Box(105, 805, 405, 865)),
            ),
            mapping = mapping,
            config = OverlayLayoutConfig(positionMode = OverlayPositionMode.AT_TEXT),
        )
        assertEquals(1, placed.size)
    }
}
