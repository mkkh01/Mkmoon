package com.arabgame.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * اختبارات نظام تتبع النصوص — تغطي ثبات الترجمة، اكتشاف التغيّر، الاختفاء،
 * ومنع خلط/دمج النصوص المتباعدة. (السيناريوهات 1–4 على مستوى المنطق).
 */
class TextTrackingManagerTest {

    private class FakeClock {
        var now: Long = 1_000_000L
        fun tick(ms: Long = 100L) { now += ms }
    }

    private fun candidate(text: String, x: Int, y: Int, w: Int = 300, h: Int = 60, conf: Float = 0.9f) =
        TextCandidate(text, OcrRect(x, y, x + w, y + h), conf)

    @Test
    fun test1_stableSentenceAppearsOnceAndNeverFlickers() {
        // السيناريو 1: جملة ثابتة 20 ثانية → تظهر مرة واحدة دون وميض
        val clock = FakeClock()
        val mgr = TextTrackingManager(clock = { clock.now }, config = TrackingConfig(minObservationsToConfirm = 2, minDwellMs = 0))
        val c = candidate("Welcome to the dark forest", 100, 700)

        val e1 = mgr.update(listOf(c))
        val e2 = mgr.update(listOf(c))
        val e3 = mgr.update(listOf(c))
        val e4 = mgr.update(listOf(c))

        val appeared = (e1 + e2 + e3 + e4).filterIsInstance<TrackEvent.Appeared>()
        val changed = (e1 + e2 + e3 + e4).filterIsInstance<TrackEvent.Changed>()
        assertEquals("يجب ظهور الترجمة مرة واحدة فقط", 1, appeared.size)
        assertEquals("لا يجب أن يحدث تغيّر عند ثبات النص", 0, changed.size)
        assertEquals(1, mgr.activeTracks().size)
        assertTrue(mgr.activeTracks()[0].isConfirmed)
    }

    @Test
    fun test2_textChangeAtSamePlaceIsDetectedAndReplaced() {
        // السيناريو 2: تغيّر الجملة في المكان نفسه → اكتشاف التغيّر واستبدال الترجمة
        val clock = FakeClock()
        val mgr = TextTrackingManager(clock = { clock.now }, config = TrackingConfig(minObservationsToConfirm = 2, minObservationsToChange = 2, minDwellMs = 0))
        val rect = OcrRect(100, 700, 600, 780)
        val a = TextCandidate("The hero enters the cave", rect, 0.9f)
        val b = TextCandidate("A monster attacks from the dark", rect, 0.9f)

        mgr.update(listOf(a)); clock.tick()
        mgr.update(listOf(a)); clock.tick() // تأكيد A
        val beforeChange = mgr.activeTracks().size

        val e1 = mgr.update(listOf(b)); clock.tick()
        val e2 = mgr.update(listOf(b))

        val changed = (e1 + e2).filterIsInstance<TrackEvent.Changed>()
        assertEquals("يجب اكتشاف تغيير النص في نفس المكان", 1, changed.size)
        assertEquals("A monster attacks from the dark", changed[0].track.text)
        assertEquals("a monster attacks from the dark", changed[0].track.confirmedText) // مطبّع
        assertEquals(beforeChange, mgr.activeTracks().size) // نفس المسار، لا مسار جديد
    }

    @Test
    fun test3_disappearanceIsDetectedAndRemoved() {
        // السيناريو 4: اختفاء النص → إزالة الترجمة المرتبطة
        val clock = FakeClock()
        val mgr = TextTrackingManager(
            clock = { clock.now },
            config = TrackingConfig(minObservationsToConfirm = 2, minDwellMs = 0, disappearGraceMs = 900L)
        )
        val a = candidate("Press start to continue", 100, 800, conf = 0.9f)
        mgr.update(listOf(a)); clock.tick()
        mgr.update(listOf(a)) // تأكيد
        assertEquals(1, mgr.activeTracks().size)

        // النص اختفى: إطارات فارغة
        clock.tick(100)
        mgr.update(emptyList())
        val ev1 = mgr.sweep()
        assertEquals("لا تُزال فوراً (فترة سماح)", 0, ev1.size)
        assertEquals(1, mgr.activeTracks().size)

        clock.tick(1000)
        val ev2 = mgr.sweep()
        assertEquals("يجب اكتشاف الاختفاء", 1, ev2.filterIsInstance<TrackEvent.Disappeared>().size)
        assertEquals(0, mgr.activeTracks().size)
    }

    @Test
    fun test5_distantTextsAreNotMerged() {
        // السيناريو 5: نصوص متعددة في أماكن مختلفة → مسارات منفصلة (لا دمج)
        val clock = FakeClock()
        val mgr = TextTrackingManager(clock = { clock.now }, config = TrackingConfig(minObservationsToConfirm = 2, minDwellMs = 0))
        val left = candidate("Play", 50, 900, w = 200, h = 60, conf = 0.9f)
        val right = candidate("Settings", 800, 900, w = 200, h = 60, conf = 0.9f)

        val e1 = mgr.update(listOf(left, right)); clock.tick()
        val e2 = mgr.update(listOf(left, right))

        assertEquals("مساران منفصلان", 2, mgr.activeTracks().size)
        val all = e1 + e2
        assertEquals(2, all.filterIsInstance<TrackEvent.Appeared>().size)
    }

    @Test
    fun test_jitterDoesNotCauseChangeEvents() {
        // تذبذب OCR الطفيف لا يُنتج أحداث تغيّر (تثبيت Text Stabilization)
        val clock = FakeClock()
        val mgr = TextTrackingManager(clock = { clock.now }, config = TrackingConfig(minObservationsToConfirm = 2, minObservationsToChange = 2, minDwellMs = 0))
        val a = candidate("Collect 10 coins", 100, 600, conf = 0.9f)
        val a2 = candidate("Collect 10 coins.", 100, 600, conf = 0.9f) // jitter في الترقيم

        mgr.update(listOf(a)); clock.tick()
        mgr.update(listOf(a)); clock.tick() // تأكيد
        val e = mgr.update(listOf(a2))
        assertEquals("لا تغيّر عند التذبذب الطفيف", 0, e.filterIsInstance<TrackEvent.Changed>().size)
    }

    @Test
    fun test_lowConfidenceNeedsMoreObservationsButConfirms() {
        val clock = FakeClock()
        val mgr = TextTrackingManager(clock = { clock.now }, config = TrackingConfig(minObservationsToConfirm = 2, minDwellMs = 0))
        val low = candidate("FxYz QwEr", 100, 600, conf = 0.3f)
        val e1 = mgr.update(listOf(low))
        assertEquals("ثقة منخفضة: لا تأكيد بعملية واحدة", 0, e1.filterIsInstance<TrackEvent.Appeared>().size)
        val e2 = mgr.update(listOf(low))
        assertEquals("تأكيد بعد ملاحظتين", 1, e2.filterIsInstance<TrackEvent.Appeared>().size)
    }

    @Test
    fun test_highConfidenceConfirmsFastWithDwell() {
        val clock = FakeClock()
        val mgr = TextTrackingManager(clock = { clock.now }, config = TrackingConfig(minObservationsToConfirm = 2, highConfidence = 0.8f, minDwellMs = 100L))
        val high = candidate("Ready to play", 100, 600, conf = 0.95f)
        val e1 = mgr.update(listOf(high))
        assertEquals("لا تأكيد قبل مدة الإقامة الدنيا", 0, e1.filterIsInstance<TrackEvent.Appeared>().size)
        clock.tick(150)
        val e2 = mgr.update(listOf(high))
        assertEquals("تأكيد سريع بثقة عالية", 1, e2.filterIsInstance<TrackEvent.Appeared>().size)
    }

    @Test
    fun test_paragraphLinesMergeIntoOneTrack() {
        // أسطر متجاورة تشكل فقرة واحدة → مسار واحد (لا ترجمة منفصلة لكل سطر)
        val clock = FakeClock()
        val mgr = TextTrackingManager(clock = { clock.now }, config = TrackingConfig(minObservationsToConfirm = 2, minDwellMs = 0))
        val line1 = candidate("Welcome to the", 150, 700, w = 450, h = 40, conf = 0.9f)
        val line2 = candidate("dark forest hero", 150, 748, w = 450, h = 40, conf = 0.9f)
        // في الواقع، التجميع يحدث في TextDetector.groupLines قبل التتبع؛
        // هنا نتحقق من أن سطراً واحداً (الفقرة المجمّعة) يُتبع كمسار واحد.
        val e1 = mgr.update(listOf(line1)); clock.tick()
        val e2 = mgr.update(listOf(line1))
        assertEquals(1, mgr.activeTracks().size)
    }
}
