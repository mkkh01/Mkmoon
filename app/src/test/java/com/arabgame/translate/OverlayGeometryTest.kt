package com.arabgame.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * اختبارات حساب مواضع صناديق الترجمة — السيناريو 5: كل ترجمة بالقرب من نصها،
 * صناديق منفصلة، داخل حدود الشاشة، بدون تراكب.
 */
class OverlayGeometryTest {

    private val density = 2.0f
    private val screenW = 1080
    private val screenH = 2340

    @Test
    fun boxIsPlacedNearSourceAbove() {
        val source = OcrRect(100, 700, 500, 780)
        val box = OverlayGeometry.computeBox(
            source, "Welcome hero", density, 1.0f, screenW, screenH, OverlayPlacement.OVER
        )
        assertTrue("الصندوق فوق النص", box.bottom <= source.top + 1)
        assertTrue("داخل حدود الشاشة", box.isInside(screenW, screenH))
    }

    @Test
    fun boxIsPlacedBelowInBelowMode() {
        val source = OcrRect(100, 700, 500, 780)
        val box = OverlayGeometry.computeBox(
            source, "Welcome hero", density, 1.0f, screenW, screenH, OverlayPlacement.BELOW
        )
        assertTrue("الصندوق أسفل النص", box.y >= source.bottom - 1)
        assertTrue(box.isInside(screenW, screenH))
    }

    @Test
    fun boxStaysInsideScreenWhenSourceAtTop() {
        val source = OcrRect(100, 20, 500, 100)
        val box = OverlayGeometry.computeBox(
            source, "A very long translated sentence that should fit", density, 1.0f,
            screenW, screenH, OverlayPlacement.OVER
        )
        assertTrue(box.isInside(screenW, screenH))
        assertTrue(box.y >= 0)
    }

    @Test
    fun distantTextsGetSeparateNonOverlappingBoxes() {
        val src1 = OcrRect(50, 900, 250, 960)
        val src2 = OcrRect(800, 900, 1000, 960)
        val box1 = OverlayGeometry.computeBox(src1, "Play", density, 1.0f, screenW, screenH, OverlayPlacement.OVER)
        val box2 = OverlayGeometry.computeBox(src2, "Settings", density, 1.0f, screenW, screenH, OverlayPlacement.OVER, existing = listOf(box1))
        assertFalse("صناديق منفصلة بدون تراكب", box1.intersects(box2))
        assertTrue(box1.isInside(screenW, screenH))
        assertTrue(box2.isInside(screenW, screenH))
    }

    @Test
    fun boxWidthGrowsWithLongerTextButStaysBounded() {
        val source = OcrRect(100, 700, 300, 760)
        val short = OverlayGeometry.computeBox(source, "OK", density, 1.0f, screenW, screenH, OverlayPlacement.OVER)
        val long = OverlayGeometry.computeBox(source, "This is a much longer translation text", density, 1.0f, screenW, screenH, OverlayPlacement.OVER)
        assertTrue("الصندوق الطويل أعرض", long.w >= short.w)
        assertTrue("العرض ضمن الحد الأقصى", long.w <= (screenW * 0.88f).toInt())
    }

    @Test
    fun overlapAvoidanceShiftsBox() {
        val source = OcrRect(100, 700, 500, 780)
        val blocker = OverlayGeometry.Box(120, 500, 460, 180) // صندوق يحتل المنطقة العلوية
        val box = OverlayGeometry.computeBox(
            source, "Welcome hero", density, 1.0f, screenW, screenH,
            OverlayPlacement.OVER, existing = listOf(blocker)
        )
        assertFalse("لا تراكب مع الصندوق القائم", box.intersects(blocker))
        assertTrue(box.isInside(screenW, screenH))
    }
}
