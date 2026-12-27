package com.arabgame.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * اختبارات محرك قرارات الإطار — تغطي سلسلة القرارات الكاملة:
 * OCR → تصفية → تتبع → الكاش → قرارات (ترجمة/عرض/إزالة).
 * (السيناريوهات 1–5 و8 على مستوى القرارات، مع تنفيذ حقيقي للمنطق).
 */
class OcrResultProcessorTest {

    private class FakeClock {
        var now: Long = 1_000_000L
        fun tick(ms: Long = 100L) { now += ms }
    }

    private lateinit var clock: FakeClock
    private lateinit var tracking: TextTrackingManager
    private lateinit var processor: OcrResultProcessor

    private fun cand(text: String, x: Int, y: Int, w: Int = 300, h: Int = 60, conf: Float = 0.9f) =
        TextCandidate(text, OcrRect(x, y, x + w, y + h), conf)

    @Before
    fun setUp() {
        clock = FakeClock()
        tracking = TextTrackingManager(clock = { clock.now }, config = TrackingConfig(minObservationsToConfirm = 2, minObservationsToChange = 2, minDwellMs = 0))
        processor = OcrResultProcessor(tracking, clock = { clock.now })
        TranslationCacheManager.init(null)
        TranslationCacheManager.clear()
    }

    @Test
    fun scenario1_stableTextTranslatesOnce() {
        // جملة ثابتة → تُطلب للترجمة مرة واحدة، ثم لا تُطلب مجدداً
        val c = cand("The hero enters the cave", 100, 700)
        val d1 = processor.process(listOf(c), "en", "ar")
        assertEquals(1, d1.toTranslate.size)
        assertEquals(0, d1.toShow.size)

        clock.tick()
        val d2 = processor.process(listOf(c), "en", "ar")
        assertEquals(0, d2.toTranslate.size) // تأكيد المسار — لا طلب جديد
        assertEquals(0, d2.toShow.size) // لا أحداث عند الثبات (لا وميض)
        assertEquals(1, tracking.activeTracks().size)
    }

    @Test
    fun scenario1b_reappearingCachedTextShowsFromCache() {
        // نص ظهر ثم اختفى ثم عاد → يُعرض من الكاش دون طلب ترجمة جديد
        val c = cand("The hero enters the cave", 100, 700)
        processor.process(listOf(c), "en", "ar")
        TranslationCacheManager.put("en", "ar", "The hero enters the cave", "دخل البطل الكهف")

        // اختفاء
        clock.tick(100); processor.process(emptyList(), "en", "ar")
        clock.tick(1000); processor.process(emptyList(), "en", "ar")
        assertEquals(0, tracking.activeTracks().size)

        // عودة
        clock.tick()
        val d = processor.process(listOf(c), "en", "ar")
        assertEquals(0, d.toTranslate.size)
        assertEquals(1, d.toShow.size)
        assertEquals(1, d.cacheHits)
    }

    @Test
    fun scenario2_textChangeTriggersNewTranslation() {
        val a = cand("First line of dialogue", 100, 700)
        processor.process(listOf(a), "en", "ar"); clock.tick()
        processor.process(listOf(a), "en", "ar"); clock.tick() // تأكيد A

        val b = cand("Second line of dialogue", 100, 700)
        val d1 = processor.process(listOf(b), "en", "ar"); clock.tick()
        val d2 = processor.process(listOf(b), "en", "ar")

        val allTranslate = d1.toTranslate + d2.toTranslate
        assertEquals("يجب طلب ترجمة النص الجديد", 1, allTranslate.size)
        assertEquals("Second line of dialogue", allTranslate[0].text)
    }

    @Test
    fun scenario4_disappearanceRemovesOverlay() {
        val a = cand("Press start to continue", 100, 800)
        processor.process(listOf(a), "en", "ar"); clock.tick()
        processor.process(listOf(a), "en", "ar") // تأكيد

        clock.tick(100)
        val d = processor.process(emptyList(), "en", "ar")
        clock.tick(1000)
        val swept = processor.process(emptyList(), "en", "ar")

        assertTrue("يجب إزالة صندوق النص المختفي", swept.toRemove.isNotEmpty())
    }

    @Test
    fun scenario5_multipleTextsGetSeparateDecisions() {
        val left = cand("Play", 50, 900, w = 200)
        val right = cand("Settings", 800, 900, w = 200)
        val d1 = processor.process(listOf(left, right), "en", "ar"); clock.tick()
        val d2 = processor.process(listOf(left, right), "en", "ar")

        val all = d1.toTranslate + d2.toTranslate
        assertEquals("نصان → قراران منفصلان", 2, all.distinctBy { it.trackId }.size)
    }

    @Test
    fun scenario6_noiseIsNotTranslated() {
        // رموز وأرقام → لا قرارات ترجمة
        val d = processor.process(
            listOf(
                cand("12:45", 100, 900),
                cand("99999", 100, 1000),
                cand("|||--", 100, 1100)
            ),
            "en", "ar"
        )
        assertEquals(0, d.toTranslate.size)
        assertEquals(0, d.toShow.size)
        assertEquals(0, d.detected)
    }

    @Test
    fun scenario8_cacheHitAvoidsRetranslation() {
        val c = cand("Collect all the coins", 100, 700)
        processor.process(listOf(c), "en", "ar")
        TranslationCacheManager.put("en", "ar", "Collect all the coins", "اجمع كل العملات")

        // اختفاء ثم ظهور جديد → كاش hit
        clock.tick(100); processor.process(emptyList(), "en", "ar")
        clock.tick(1000); processor.process(emptyList(), "en", "ar")
        clock.tick()
        val d = processor.process(listOf(c), "en", "ar")
        assertEquals("كاش hit → عرض مباشر بدون ترجمة", 1, d.toShow.size)
        assertEquals(0, d.toTranslate.size)
        assertEquals(1, d.cacheHits)
    }

    @Test
    fun noDuplicateOverlaysForSameTrack() {
        // نفس المسار لا يُنتج عدة نسخ (معرّف ثابت)
        val c = cand("Ready when you are", 100, 600)
        processor.process(listOf(c), "en", "ar"); clock.tick()
        processor.process(listOf(c), "en", "ar")
        val d3 = processor.process(listOf(c), "en", "ar")
        assertEquals(0, d3.toTranslate.size)
        assertFalse(d3.toRemove.isNotEmpty())
        assertEquals(1, tracking.activeTracks().size)
    }
}
