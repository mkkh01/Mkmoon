package com.arabgame.translate

/**
 * قرارات إطار واحد بعد تحليل OCR:
 * - [toTranslate] نصوص مؤكدة تحتاج ترجمة (مع معرّف المسار).
 * - [toShow] ترجمات جاهزة للعرض (من الكاش أو نتيجة ترجمة).
 * - [toRemove] معرّفات مسارات اختفت (يجب إزالة صناديقيها).
 */
data class FrameDecision(
    val toTranslate: List<TranslateRequest>,
    val toShow: List<ShowUpdate>,
    val toRemove: List<String>,
    val cacheHits: Int,
    val detected: Int
) {
    data class TranslateRequest(val trackId: String, val text: String)
    data class ShowUpdate(val trackId: String, val text: String)
}

/**
 * محرك قرارات الإطار: يجمع TextFilteringEngine + TextTrackingManager + الكاش
 * وينتج قرارات العرض/الترجمة/الإزالة لكل إطار OCR.
 *
 * العلاقة الدائمة المُحافظ عليها:
 * النص المكتشف ← إحداثياته (في المسار) ← ترجمته (الكاش أو محرك الترجمة) ← موضع العرض (by trackId).
 */
class OcrResultProcessor(
    private val tracking: TextTrackingManager,
    private val clock: () -> Long = System::currentTimeMillis
) {

    fun process(
        candidates: List<TextCandidate>,
        sourceLang: String,
        targetLang: String,
        ignoreTopPx: Int = 0
    ): FrameDecision {
        // 1) تصفية النصوص (ثقة OCR، ضوضاء، أرقام، رموز، لغة الهدف، شريط الحالة)
        val filtered = TextFilteringEngine.filter(candidates, targetLang, ignoreTopPx)

        // 2) تتبع الإطار (ظهور / تغيّر / اختفاء، مع التثبيت)
        val events = tracking.update(filtered)

        val toTranslate = ArrayList<FrameDecision.TranslateRequest>()
        val toShow = ArrayList<FrameDecision.ShowUpdate>()
        val toRemove = ArrayList<String>()
        var cacheHits = 0

        for (event in events) {
            when (event) {
                is TrackEvent.Appeared -> {
                    if (handleText(event.track, toTranslate, toShow, sourceLang, targetLang)) cacheHits++
                }
                is TrackEvent.Changed -> {
                    if (handleText(event.track, toTranslate, toShow, sourceLang, targetLang)) cacheHits++
                }
                is TrackEvent.Disappeared -> toRemove.add(event.id)
            }
        }

        // 3) تنظيف دوري (إزالة النصوص المختفية حتى لو لم يتغير الإطار)
        for (event in tracking.sweep()) {
            if (event is TrackEvent.Disappeared) toRemove.add(event.id)
        }

        return FrameDecision(
            toTranslate = toTranslate,
            toShow = toShow,
            toRemove = toRemove.distinct(),
            cacheHits = cacheHits,
            detected = filtered.size
        )
    }

    /**
     * معالجة نص مؤكد: إذا found في الكاش تُعرض الترجمة فوراً وتعاد true (hit)،
     * وإلا تُضاف لطلب الترجمة وتعاد false.
     */
    private fun handleText(
        track: TrackedText,
        toTranslate: MutableList<FrameDecision.TranslateRequest>,
        toShow: MutableList<FrameDecision.ShowUpdate>,
        sourceLang: String,
        targetLang: String
    ): Boolean {
        val cached = TranslationCacheManager.get(sourceLang, targetLang, track.text)
        if (cached != null) {
            toShow.add(FrameDecision.ShowUpdate(track.id, cached))
            return true
        }
        toTranslate.add(FrameDecision.TranslateRequest(track.id, track.text))
        return false
    }
}
