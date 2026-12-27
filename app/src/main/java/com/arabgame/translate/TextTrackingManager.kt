package com.arabgame.translate

import kotlin.math.abs

/**
 * نموذج نص مرشّح (بعد التصفية) يحتوي على النص وإحداثياته وثقة الـ OCR.
 * العلاقة الدائمة: النص المكتشف ← إحداثياته (rect) ← (الترجمة تُدار بواسطة
 * TranslationManager وتُعرض بواسطة OverlayManager بمفتاح trackId).
 */
data class TextCandidate(
    val text: String,
    val rect: OcrRect,
    val confidence: Float
)

/**
 * إعدادات تتبع النصوص (قيم معدلة بعناية لتحقيق التوازن بين سرعة الاكتشاف والثبات).
 */
data class TrackingConfig(
    /** عدد الملاحظات المتتالية اللازمة لتأكيد نص جديد (منع الترجمات العشوائية من تذبذب OCR). */
    val minObservationsToConfirm: Int = 2,
    /** إذا كانت ثقة OCR عالية، نؤكد بعملية واحدة (يسرّع اكتشاف الحوار الجديد). */
    val highConfidence: Float = 0.80f,
    /** الحد الأدنى من المدة (ms) التي يجب أن يظهرها النص قبل التأكيد (حتى مع ثقة عالية). */
    val minDwellMs: Long = 120L,
    /** عدد الملاحظات المتتالية لتأكيد تغيّر النص في نفس المكان (منع الترجمة الجزئية الخاطئة). */
    val minObservationsToChange: Int = 2,
    /** فترة السماح (ms) بعد غياب النص قبل اعتباره مختفياً (يُنفَّذ عبر sweep الدوري). */
    val disappearGraceMs: Long = 900L,
    /** عدد الإطارات المفقودة المتتالية قبل إزالة النص (إطارات OCR). */
    val maxMissFrames: Int = 4,
    /** أقصى مدة (ms) لنص غير مؤكد قبل إسقاطه (لم يثبت أبدًا). */
    val maxPendingMs: Long = 4000L,
    /** حد أقصى لعدد النصوص المTracker في نفس الوقت (حماية من الذاكرة). */
    val maxTracks: Int = 120
)

enum class TrackState { PENDING, CONFIRMED }

/**
 * نص تُتبع حياته عبر الإطارات: له معرف ثابت [id] يبقى صالحاً طالما ظهر على الشاشة.
 */
class TrackedText(
    val id: String,
    text: String,
    rect: OcrRect,
    confidence: Float,
    val firstSeenMs: Long
) {
    var text: String = text
        private set
    var rect: OcrRect = rect
        private set
    var confidence: Float = confidence
        private set
    var lastSeenMs: Long = firstSeenMs
        private set
    var observations: Int = 1
        private set
    var state: TrackState = TrackState.PENDING
        private set
    /** النص المؤكد الأخير (المرجعي للترجمة المعروضة). */
    var confirmedText: String = normalize(text)
        private set
    var lastConfirmedText: String = normalize(text)
        private set
    /** عدد الملاحظات المتتالية التي اختلف فيها النص عن المؤكد (لتأكيد التغيّر). */
    var changeCandidates: Int = 0
        private set
    var missedFrames: Int = 0
        private set
    var lastMissMs: Long = firstSeenMs
        private set
    /** هل النص يحتاج إعادة مسح للتأكيد (ثقة منخفضة ولم يصل لعدد الملاحظات). */
    var needsConfirmRescan: Boolean = false
        internal set

    val isConfirmed: Boolean get() = state == TrackState.CONFIRMED

    fun observe(candidate: TextCandidate, now: Long) {
        text = candidate.text
        rect = candidate.rect
        confidence = candidate.confidence
        lastSeenMs = now
        observations++
        missedFrames = 0
    }

    fun markMissed(now: Long) {
        missedFrames++
        lastMissMs = now
    }

    fun confirm(now: Long) {
        state = TrackState.CONFIRMED
        confirmedText = normalize(text)
        lastConfirmedText = confirmedText
        changeCandidates = 0
        needsConfirmRescan = false
    }

    fun tryConfirm(now: Long, config: TrackingConfig): Boolean {
        if (state == TrackState.CONFIRMED) return false
        if (observations >= config.minObservationsToConfirm) return true
        if (observations >= 1 &&
            confidence >= config.highConfidence &&
            now - firstSeenMs >= config.minDwellMs
        ) return true
        return false
    }

    fun registerChangeCandidate(config: TrackingConfig): Boolean {
        val current = normalize(text)
        if (current != lastConfirmedText) {
            changeCandidates++
            if (changeCandidates >= config.minObservationsToChange) {
                lastConfirmedText = current
                confirmedText = current
                return true
            }
        } else {
            changeCandidates = 0
        }
        return false
    }

    private fun normalize(s: String): String = TextDetector.normalizeKey(s)
}

/** أحداث التتبع التي تُنتجها المرور عبر إطارات OCR. */
sealed interface TrackEvent {
    data class Appeared(val track: TrackedText) : TrackEvent
    data class Changed(val track: TrackedText, val oldText: String) : TrackEvent
    data class Disappeared(val id: String) : TrackEvent
}

/**
 * مدير تتبع النصوص: يربط نتائج OCR عبر الإطارات بمعرفات ثابتة، ويكتشف
 * الظهور / التغيّر / الاختفاء، مع تثبيت تذبذب OCR (Debouncing + Stabilization).
 *
 * الخوارزمية:
 * 1. كل إطار: تُطابَق المرشحات مع النصوص النشطة بالقرب الجغرافي + تشابه النص.
 * 2. مطابقة → تحديث المسار (نفس المعرف) — لا يختفي الصندوق ما دام النص في مكانه.
 * 3. نص جديد → مسار جديد (PENDING) لا يُترجم/يُعرض إلا بعد التأكيد.
 * 4. تغيّر نص مؤكد → يتطلب [minObservationsToChange] ملاحظات متتالية (منع الترجمات العشوائية).
 * 5. غياب → عبر [sweep] الدوري (لا يعتمد على OCR فقط، لأن الإطارات غير المتغيّرة لا تُحلَّل).
 */
class TextTrackingManager(
    private val clock: () -> Long = System::currentTimeMillis,
    private val config: TrackingConfig = TrackingConfig()
) {

    private val tracks = LinkedHashMap<String, TrackedText>()
    private var seq = 0L

    /**
     * معالجة إطار OCR: تطابق + تحديث + إنتاج أحداث.
     * [candidates] هي النصوص المرشّحة المؤكدة من TextFilteringEngine لهذا الإطار.
     */
    fun update(candidates: List<TextCandidate>): List<TrackEvent> {
        val now = clock()
        val events = ArrayList<TrackEvent>()
        if (candidates.isEmpty()) {
            tracks.values.forEach { it.markMissed(now) }
            return events
        }

        // 1) مطابقة كل مرشّح مع أفضل مسار موجود
        val usedTracks = HashSet<String>()
        val matchedCandidates = HashSet<TextCandidate>()

        for (candidate in candidates) {
            var best: TrackedText? = null
            var bestScore = -1f
            for (track in tracks.values) {
                if (usedTracks.contains(track.id)) continue
                val score = matchScore(track, candidate)
                if (score > bestScore) {
                    bestScore = score
                    best = track
                }
            }
            if (best != null && bestScore >= MATCH_THRESHOLD) {
                best.observe(candidate, now)
                usedTracks.add(best.id)
                matchedCandidates.add(candidate)

                // تأكيد النص (مرة واحدة عند الانتقال PENDING → CONFIRMED)
                if (best.tryConfirm(now, config)) {
                    val oldText = best.lastConfirmedText
                    best.confirm(now)
                    if (oldText == best.confirmedText) {
                        events.add(TrackEvent.Appeared(best))
                    } else {
                        events.add(TrackEvent.Changed(best, oldText))
                    }
                } else {
                    best.needsConfirmRescan = true
                }

                // تغيّر نص مؤكد (يتطلب عدد ملاحظات متتالية — يمنع الترجمات العشوائية)
                if (best.state == TrackState.CONFIRMED) {
                    val oldConfirmed = best.lastConfirmedText
                    if (best.registerChangeCandidate(config)) {
                        events.add(TrackEvent.Changed(best, oldConfirmed))
                    }
                }
            }
        }

        // 2) مسار جديد لكل مرشّح غير متطابق
        for (candidate in candidates) {
            if (matchedCandidates.contains(candidate)) continue
            if (candidate.rect.width < 4 || candidate.rect.height < 4) continue
            val id = "t${seq++}"
            val track = TrackedText(id, candidate.text, candidate.rect, candidate.confidence, now)
            if (track.tryConfirm(now, config)) {
                track.confirm(now)
                events.add(TrackEvent.Appeared(track))
            } else {
                track.needsConfirmRescan = true
            }
            if (tracks.size < config.maxTracks) {
                tracks[id] = track
            } else {
                // الحماية: إزالة أقدم مسار غير مؤكد
                val oldestPending = tracks.values.firstOrNull { !it.isConfirmed }
                if (oldestPending != null) {
                    tracks.remove(oldestPending.id)
                    events.add(TrackEvent.Disappeared(oldestPending.id))
                    tracks[id] = track
                }
            }
        }

        // 3) تسجيل غياب المسارات غير المتطابقة هذا الإطار
        for (track in tracks.values) {
            if (!usedTracks.contains(track.id)) {
                track.markMissed(now)
            }
        }
        return events
    }

    /**
     * تنظيف دوري (ينفَّذ حتى بدون OCR، لأن الإطارات غير المتغيّرة لا تُحلَّل).
     * يزيل النصوص التي اختفت ولم يعد لها مقابل (بناءً على آخر ظهور فعلي).
     */
    fun sweep(): List<TrackEvent> {
        val now = clock()
        val events = ArrayList<TrackEvent>()
        val toRemove = ArrayList<String>()
        for (track in tracks.values) {
            val tooLongPending = !track.isConfirmed && now - track.firstSeenMs > config.maxPendingMs
            val gone = track.isConfirmed &&
                (now - track.lastSeenMs > config.disappearGraceMs ||
                    track.missedFrames >= config.maxMissFrames)
            if (tooLongPending || gone) {
                toRemove.add(track.id)
                events.add(TrackEvent.Disappeared(track.id))
            }
        }
        toRemove.forEach { tracks.remove(it) }
        return events
    }

    fun activeTracks(): List<TrackedText> = ArrayList(tracks.values)

    fun getTrack(id: String): TrackedText? = tracks[id]

    fun hasUnconfirmedPending(): Boolean = tracks.values.any { !it.isConfirmed }

    fun clear() {
        tracks.clear()
        seq = 0L
    }

    val trackCount: Int get() = tracks.size

    /**
     * درجة تطابق مسار موجود مع مرشّح جديد: تقارب مكاني + تشابه نصي.
     * يضمن عدم دمج نصوص متباعدة، وعدم خلط ترجمات نصوص مختلفة.
     */
    private fun matchScore(track: TrackedText, candidate: TextCandidate): Float {
        val tr = track.rect
        val cr = candidate.rect
        val interW = minOf(tr.right, cr.right) - maxOf(tr.left, cr.left)
        val interH = minOf(tr.bottom, cr.bottom) - maxOf(tr.top, cr.top)
        if (interW > 0 && interH > 0) {
            val inter = interW.toFloat() * interH
            val union = (tr.width.toFloat() * tr.height) + (cr.width.toFloat() * cr.height) - inter
            val iou = if (union > 0f) inter / union else 0f
            if (iou >= 0.30f) {
                return 0.6f + 0.4f * TextDetector.isSimilarKey(track.text, candidate.text).let { if (it) 1f else 0f }
            }
        }
        // تقارب المراكز
        val dx = abs(tr.centerX - cr.centerX)
        val dy = abs(tr.centerY - cr.centerY)
        val maxDim = maxOf(tr.width, tr.height).coerceAtLeast(1)
        val centerDist = (dx + dy).toFloat() / (2f * maxDim)
        if (centerDist <= 0.45f) {
            val textSimilar = if (TextDetector.isSimilarKey(track.text, candidate.text)) 1f else 0f
            return 0.4f * (1f - centerDist) + 0.6f * textSimilar
        }
        return -1f
    }

    private companion object {
        const val MATCH_THRESHOLD = 0.5f
    }
}
