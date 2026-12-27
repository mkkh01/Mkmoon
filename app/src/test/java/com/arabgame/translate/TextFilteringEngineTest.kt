package com.arabgame.translate

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * اختبارات محرك تصفية النصوص — السيناريو 6: لا تتحول الرموز والأرقام
 * وعناصر واجهة الهاتف إلى صناديق ترجمة عشوائية.
 */
class TextFilteringEngineTest {

    private fun cand(text: String, x: Int = 100, y: Int = 500, w: Int = 300, h: Int = 60, conf: Float = 0.9f) =
        TextCandidate(text, OcrRect(x, y, x + w, y + h), conf)

    @Test
    fun realEnglishTextIsAccepted() {
        assertTrue(TextFilteringEngine.isRelevant(cand("Press start to play"), targetLang = "ar"))
        assertTrue(TextFilteringEngine.isRelevant(cand("Settings menu"), targetLang = "ar"))
        assertTrue(TextFilteringEngine.isRelevant(cand("Tap to begin", conf = 0.8f), targetLang = "ar"))
    }

    @Test
    fun numbersAndSymbolsAreRejected() {
        assertFalse(TextFilteringEngine.isRelevant(cand("12:45"), targetLang = "ar"))
        assertFalse(TextFilteringEngine.isRelevant(cand("99999"), targetLang = "ar"))
        assertFalse(TextFilteringEngine.isRelevant(cand("|||--"), targetLang = "ar"))
        assertFalse(TextFilteringEngine.isRelevant(cand("100%"), targetLang = "ar"))
        assertFalse(TextFilteringEngine.isRelevant(cand("---"), targetLang = "ar"))
    }

    @Test
    fun lowConfidenceIsRejected() {
        assertFalse(TextFilteringEngine.isRelevant(cand("FxYz QwEr", conf = 0.3f), targetLang = "ar"))
        assertTrue(TextFilteringEngine.isRelevant(cand("FxYz QwEr", conf = 0.55f), targetLang = "ar"))
        // ثقة غير متوفرة (0) → يُعوّض بالفحص اللغوي
        assertTrue(TextFilteringEngine.isRelevant(cand("Hello world", conf = 0f), targetLang = "ar"))
    }

    @Test
    fun arabicTargetTextIsSkipped() {
        assertFalse(TextFilteringEngine.isRelevant(cand("مرحبا بك في اللعبة"), targetLang = "ar"))
        assertTrue(TextFilteringEngine.isRelevant(cand("Hello friend"), targetLang = "ar"))
    }

    @Test
    fun statusBarRegionIsIgnored() {
        // نصوص شريط الحالة العلوي (رموز النظام والإشعارات) تُهمل
        assertFalse(TextFilteringEngine.isRelevant(cand("12:30", y = 10, h = 30), targetLang = "ar", ignoreTopPx = 60))
        assertTrue(TextFilteringEngine.isRelevant(cand("Hello world", y = 200, h = 30), targetLang = "ar", ignoreTopPx = 60))
    }

    @Test
    fun tinyElementsAreRejected() {
        assertFalse(TextFilteringEngine.isRelevant(cand("OK", w = 20, h = 8), targetLang = "ar"))
    }

    @Test
    fun cacheableSourceValidation() {
        assertTrue(TextFilteringEngine.isCacheableSourceText("Press start", "ar"))
        assertFalse(TextFilteringEngine.isCacheableSourceText("", "ar"))
        assertFalse(TextFilteringEngine.isCacheableSourceText("123", "ar"))
        assertFalse(TextFilteringEngine.isCacheableSourceText("|||", "ar"))
        assertFalse(TextFilteringEngine.isCacheableSourceText("مرحبا", "ar"))
    }
}
