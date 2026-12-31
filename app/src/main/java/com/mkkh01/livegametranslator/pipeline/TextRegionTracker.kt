package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import com.mkkh01.livegametranslator.ocr.TextNormalizer

enum class TranslationState { PENDING, READY, FAILED }

/** A text region followed across frames. [revision] increments whenever the text changes. */
data class TrackedRegion(
    val id: Long,
    val sceneGeneration: Long,
    val box: Box,
    val sourceText: String,
    val revision: Long,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val observations: Int,
    val translatedText: String? = null,
    val translationRevision: Long = 0L,
    val translationState: TranslationState = TranslationState.PENDING,
    val requestedRevision: Long = 0L,
    val attempts: Int = 0,
    val nextRetryAtMs: Long = 0L,
    val language: String? = null,
) {
    /**
     * True when something can be drawn for this region.
     *
     * Note: the previous translation is kept on screen while a newer revision is being translated.
     * Clearing it (the 1.0.4 behaviour) made the overlay blink: text -> empty -> new text within a
     * few hundred milliseconds, which the user reported as flickering.
     */
    val hasTranslation: Boolean
        get() = !translatedText.isNullOrBlank()

    /** True when the drawn translation belongs to the current text revision. */
    val isTranslationUpToDate: Boolean
        get() = translationState == TranslationState.READY && translationRevision == revision
}

data class TrackerConfig(
    /** Minimum IoU to consider an OCR block as "the same region" as a tracked one. */
    val iouMatchThreshold: Float = 0.2f,
    /**
     * A region must be missing for this long before its overlay is removed (anti-flicker).
     * Raised to 1.5 s in 1.0.5: a single whole-screen OCR pass can miss one line by accident, and
     * the old 700 ms grace deleted the translation and redrew it a frame later.
     */
    val disappearGraceMs: Long = 1_500L,
    /** How many times a text must be observed before it is sent to translation. */
    val stabilityObservations: Int = 2,
    /** Upper bound of tracked regions. A full PDF page or a launcher grid can hold ~40 texts. */
    val maxTracks: Int = 64,
    /** Similarity above which two OCR outputs are considered the same text. */
    val sameTextSimilarity: Float = 0.9f,
    /** Short UI labels ("OK", "HP", "EXIT") are worth translating too. */
    val minLetters: Int = 2,
    /** A text that stays on screen this long is considered stable even if it was seen once. */
    val stabilityWindowMs: Long = 300L,
    val maxAttempts: Int = 3,
    val retryDelayMs: Long = 2_500L,
)

data class TrackerUpdate(
    val active: List<TrackedRegion>,
    /** Regions that need a translation request right now. */
    val translatable: List<TrackedRegion>,
    val removedIds: List<Long>,
    val staleTranslationsDropped: Int,
    val duplicatesSkipped: Int,
    val changedTexts: Int,
)

enum class ApplyOutcome { APPLIED, STALE, UNKNOWN }

/**
 * Heart of the "always on" behaviour.
 *
 * Responsibilities:
 *  - match OCR blocks to previously tracked screen regions (IoU),
 *  - assign a monotonically increasing revision to every text change,
 *  - de-duplicate OCR noise ([TextNormalizer.isPracticallySame]),
 *  - keep an overlay alive during short detection gaps (anti-flicker grace period),
 *  - reject translations that arrive after the text changed (stale results).
 *
 * Pure Kotlin, no Android dependencies, fully unit tested.
 */
class TextRegionTracker(private val config: TrackerConfig = TrackerConfig()) {

    private val tracks = LinkedHashMap<Long, TrackedRegion>()
    private var nextId = 1L
    @Volatile
    var sceneGeneration: Long = 0L
        private set

    /**
     * @param urgent true right after a new scene appeared (page turn, zoom, another app): new
     * regions are translated immediately instead of waiting to be observed twice.
     */
    @Synchronized
    fun update(observations: List<OcrTextBlock>, nowMs: Long, urgent: Boolean = false): TrackerUpdate {
        val usable = observations
            .mapNotNull { block ->
                val text = TextNormalizer.sanitizeForTranslation(block.text)
                if (!TextNormalizer.isTranslatable(text, config.minLetters)) null
                else block.copy(text = text)
            }
            .sortedByDescending { it.box.area }

        val matched = HashMap<Long, OcrTextBlock>()
        val unmatched = ArrayList<OcrTextBlock>()
        for (block in usable) {
            var bestId: Long? = null
            var bestScore = config.iouMatchThreshold
            for (track in tracks.values) {
                if (matched.containsKey(track.id)) continue
                val score = track.box.iou(block.box)
                if (score >= bestScore) {
                    bestScore = score
                    bestId = track.id
                }
            }
            if (bestId != null) matched[bestId] = block else unmatched.add(block)
        }

        var changedTexts = 0
        var duplicatesSkipped = 0
        val removed = ArrayList<Long>()

        // 1) existing tracks that were seen again
        for ((id, block) in matched) {
            val existing = tracks[id] ?: continue
            val sameText = TextNormalizer.isPracticallySame(
                existing.sourceText,
                block.text,
                config.sameTextSimilarity,
            )
            val updated = if (sameText) {
                duplicatesSkipped++
                existing.copy(
                    box = stableBox(existing.box, block.box),
                    lastSeenMs = nowMs,
                    observations = existing.observations + 1,
                )
            } else {
                changedTexts++
                existing.copy(
                    box = stableBox(existing.box, block.box),
                    sourceText = block.text,
                    revision = existing.revision + 1,
                    lastSeenMs = nowMs,
                    observations = existing.observations + 1,
                    // Keep the previous translation visible until the new one arrives.
                    translatedText = existing.translatedText,
                    translationRevision = existing.translationRevision,
                    translationState = TranslationState.PENDING,
                    requestedRevision = 0L,
                    attempts = 0,
                    nextRetryAtMs = 0L,
                    language = block.detectedLanguage,
                )
            }
            tracks[id] = updated
        }

        // 2) tracks that disappeared (grace period keeps the overlay stable)
        val iterator = tracks.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (matched.containsKey(entry.key)) continue
            if (nowMs - entry.value.lastSeenMs > config.disappearGraceMs) {
                iterator.remove()
                removed.add(entry.key)
            }
        }

        // 3) brand new regions
        for (block in unmatched) {
            // The same text read twice in the same spot (whole-screen pass + region pass) must not
            // create a second translation: extend the existing region instead.
            val duplicate = tracks.values.firstOrNull { existing ->
                nowMs - existing.lastSeenMs <= config.disappearGraceMs &&
                    TextNormalizer.compact(existing.sourceText) == TextNormalizer.compact(block.text) &&
                    nearSameSpot(existing.box, block.box)
            }
            if (duplicate != null) {
                duplicatesSkipped++
                tracks[duplicate.id] = duplicate.copy(
                    box = duplicate.box.union(block.box),
                    lastSeenMs = nowMs,
                    observations = duplicate.observations + 1,
                )
                continue
            }
            if (tracks.size >= config.maxTracks) {
                // Only evict a region that was NOT seen in this update, so a full screen of text
                // cannot evict itself over and over (that thrash is why v1.0.3 translated one
                // line out of 44).
                val coldest = tracks.values
                    .filter { it.lastSeenMs < nowMs }
                    .minByOrNull { it.lastSeenMs }
                if (coldest == null) {
                    // Every track is on screen right now: skip this extra block instead of
                    // destroying live translations.
                    continue
                }
                tracks.remove(coldest.id)
                removed.add(coldest.id)
            }
            val id = nextId++
            tracks[id] = TrackedRegion(
                id = id,
                sceneGeneration = sceneGeneration,
                box = block.box,
                sourceText = block.text,
                revision = 1L,
                firstSeenMs = nowMs,
                lastSeenMs = nowMs,
                observations = 1,
                translationState = TranslationState.PENDING,
                language = block.detectedLanguage,
            )
        }

        // 4) what needs a translation now
        val translatable = tracks.values.filter { track ->
            when {
                track.translationState == TranslationState.READY -> false
                // A failed translation is retried after the back-off delay, a limited number
                // of times, regardless of the "already requested" marker.
                track.translationState == TranslationState.FAILED ->
                    nowMs >= track.nextRetryAtMs && track.attempts < config.maxAttempts
                track.requestedRevision == track.revision -> false
                urgent -> true
                track.observations >= config.stabilityObservations -> true
                nowMs - track.firstSeenMs >= config.stabilityWindowMs -> true
                nowMs - track.firstSeenMs >= config.disappearGraceMs -> true
                else -> false
            }
        }

        return TrackerUpdate(
            active = tracks.values.toList(),
            translatable = translatable,
            removedIds = removed,
            staleTranslationsDropped = 0,
            duplicatesSkipped = duplicatesSkipped,
            changedTexts = changedTexts,
        )
    }

    /**
     * Keeps the geometry of a region calm.
     *
     * OCR is not pixel-stable: the same line moves a few pixels and changes height a little on
     * every pass. Copying that noise straight into the overlay made the Arabic boxes "change every
     * second, sometimes lower, sometimes higher, with a different size" (user report). So:
     *  - movements smaller than a third of the line height are ignored completely,
     *  - larger but still noisy movements are smoothed (40 % towards the new box),
     *  - only a real move (new line of dialogue) replaces the box.
     */
    private fun stableBox(current: Box, measured: Box): Box {
        // Zooming the page changes the text size, not just its position: accept that immediately.
        val zoomed = current.height > 0 &&
            (measured.height.toFloat() / current.height.toFloat() > ZOOM_RATIO ||
                current.height.toFloat() / measured.height.coerceAtLeast(1).toFloat() > ZOOM_RATIO)
        if (zoomed) return measured
        val toleranceY = maxOf(MIN_JITTER_PX, current.height / 3)
        val toleranceX = maxOf(MIN_JITTER_PX, current.width / 10)
        val dy = kotlin.math.abs(current.centerY - measured.centerY)
        val dx = kotlin.math.abs(current.left - measured.left)
        val dh = kotlin.math.abs(current.height - measured.height)
        if (dy <= toleranceY && dx <= toleranceX && dh <= toleranceY) return current
        val bigMove = dy > toleranceY * 2 || dh > toleranceY * 2 || dx > toleranceX * 3
        if (bigMove) return measured
        return Box(
            left = lerp(current.left, measured.left),
            top = lerp(current.top, measured.top),
            right = lerp(current.right, measured.right),
            bottom = lerp(current.bottom, measured.bottom),
        )
    }

    private fun lerp(from: Int, to: Int): Int = (from + (to - from) * SMOOTHING).toInt()

    private fun nearSameSpot(a: Box, b: Box): Boolean {
        val verticalDistance = kotlin.math.abs(a.centerY - b.centerY)
        val allowed = maxOf(a.height, b.height, 1) * 0.7f
        if (verticalDistance > allowed) return false
        val overlapLeft = maxOf(a.left, b.left)
        val overlapRight = minOf(a.right, b.right)
        val overlap = (overlapRight - overlapLeft).coerceAtLeast(0)
        val smallest = minOf(a.width, b.width).coerceAtLeast(1)
        return overlap.toFloat() / smallest.toFloat() >= 0.3f
    }

    /** Marks that a translation request has been dispatched for [revision]. */
    @Synchronized
    fun markRequested(trackId: Long, revision: Long) {
        val track = tracks[trackId] ?: return
        if (track.revision != revision) return
        tracks[trackId] = track.copy(requestedRevision = revision, attempts = track.attempts + 1)
    }

    /**
     * Applies a translation result. Returns [ApplyOutcome.STALE] when the text changed while the
     * request was in flight, so the overlay can never show an outdated translation.
     */
    @Synchronized
    fun applyTranslation(
        trackId: Long,
        revision: Long,
        translated: String,
        expectedSceneGeneration: Long? = null,
    ): ApplyOutcome {
        val track = tracks[trackId] ?: return ApplyOutcome.UNKNOWN
        if (expectedSceneGeneration != null &&
            (track.sceneGeneration != expectedSceneGeneration || sceneGeneration != expectedSceneGeneration)
        ) return ApplyOutcome.STALE
        if (track.revision != revision) return ApplyOutcome.STALE
        val text = translated.trim()
        if (text.isEmpty()) return ApplyOutcome.STALE
        tracks[trackId] = track.copy(
            translatedText = text,
            translationRevision = revision,
            translationState = TranslationState.READY,
        )
        return ApplyOutcome.APPLIED
    }

    @Synchronized
    fun failTranslation(trackId: Long, revision: Long, nowMs: Long) {
        val track = tracks[trackId] ?: return
        if (track.revision != revision) return
        tracks[trackId] = track.copy(
            translationState = TranslationState.FAILED,
            nextRetryAtMs = nowMs + config.retryDelayMs,
        )
    }

    @Synchronized
    fun snapshot(): List<TrackedRegion> = tracks.values.toList()

    @Synchronized
    fun track(trackId: Long): TrackedRegion? = tracks[trackId]

    @Synchronized
    fun clear() {
        tracks.clear()
        sceneGeneration++
    }

    private companion object {
        const val MIN_JITTER_PX = 6
        const val SMOOTHING = 0.4f
        /** A line that becomes 40 % taller/shorter is a zoom change, not OCR noise. */
        const val ZOOM_RATIO = 1.4f
    }
}
