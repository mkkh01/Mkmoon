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
    val confidence: Float? = null,
    val candidateText: String? = null,
    val candidateObservations: Int = 0,
    val candidateConfidence: Float? = null,
    val missingObservations: Int = 0,
) {
    /**
     * True when something can be drawn for this region.
     *
     * A translation is visible only when it belongs to the current OCR revision; stale text is
     * hidden immediately when the recognized source changes.
     */
    val hasTranslation: Boolean
        get() = !translatedText.isNullOrBlank()

    /** True when the drawn translation belongs to the current text revision. */
    val isTranslationUpToDate: Boolean
        get() = translationState == TranslationState.READY && translationRevision == revision
}

data class TrackerConfig(
    /** Minimum IoU to consider an OCR block as "the same region" as a tracked one. */
    val iouMatchThreshold: Float = 0.15f,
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
    /** Reject low-confidence OCR before it can churn a translation region. */
    val minConfidence: Float = 0.48f,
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
 *  - match OCR blocks to previously tracked screen regions (IoU + containment),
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

    @Synchronized
    fun update(
        observations: List<OcrTextBlock>,
        nowMs: Long,
        advanceStability: Boolean = true,
        protectedTrackIds: Set<Long> = emptySet(),
    ): TrackerUpdate {
        val usable = observations
            .mapNotNull { block ->
                val text = TextNormalizer.sanitizeForTranslation(block.text)
                if (TextNormalizer.translationRejectionReason(
                        raw = block.text,
                        confidence = block.confidence,
                        minConfidence = config.minConfidence,
                        minLetters = config.minLetters,
                    ) != null
                ) null else block.copy(text = text)
            }
            .sortedByDescending { it.box.area }

        val matched = HashMap<Long, OcrTextBlock>()
        val unmatched = ArrayList<OcrTextBlock>()
        for (block in usable) {
            var bestId: Long? = null
            var bestScore = 0f
            for (track in tracks.values) {
                if (matched.containsKey(track.id)) continue
                val score = matchScore(track, block)
                if (score > bestScore) {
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
            val partialOfExisting = !sameText && isPartialSubset(existing.sourceText, block.text)
            val updated = if (sameText) {
                duplicatesSkipped++
                existing.copy(
                    box = stableBox(existing.box, block.box),
                    lastSeenMs = nowMs,
                    observations = existing.observations + (if (advanceStability) 1 else 0),
                    confidence = block.confidence ?: existing.confidence,
                    candidateText = if (advanceStability) null else existing.candidateText,
                    candidateObservations = if (advanceStability) 0 else existing.candidateObservations,
                    candidateConfidence = if (advanceStability) null else existing.candidateConfidence,
                    missingObservations = if (advanceStability) 0 else existing.missingObservations,
                )
            } else if (partialOfExisting && (existing.hasTranslation || existing.observations >= config.stabilityObservations)) {
                duplicatesSkipped++
                existing.copy(
                    box = stableBox(existing.box, block.box),
                    lastSeenMs = nowMs,
                    observations = existing.observations + (if (advanceStability) 1 else 0),
                    confidence = block.confidence ?: existing.confidence,
                    candidateText = if (advanceStability) null else existing.candidateText,
                    candidateObservations = if (advanceStability) 0 else existing.candidateObservations,
                    candidateConfidence = if (advanceStability) null else existing.candidateConfidence,
                    missingObservations = if (advanceStability) 0 else existing.missingObservations,
                )
            } else {
                if (!advanceStability) {
                    existing.copy(lastSeenMs = nowMs)
                } else {
                    val candidateMatches = existing.candidateText?.let {
                        TextNormalizer.isPracticallySame(it, block.text, config.sameTextSimilarity)
                    } == true
                    val candidateObservations = if (candidateMatches) {
                        existing.candidateObservations + 1
                    } else {
                        1
                    }
                    if (candidateObservations >= config.stabilityObservations) {
                        changedTexts++
                        existing.copy(
                            box = stableBox(existing.box, block.box),
                            sourceText = block.text,
                            revision = existing.revision + 1,
                            firstSeenMs = nowMs,
                            lastSeenMs = nowMs,
                            observations = config.stabilityObservations,
                            translatedText = null,
                            translationRevision = 0L,
                            translationState = TranslationState.PENDING,
                            requestedRevision = 0L,
                            attempts = 0,
                            nextRetryAtMs = 0L,
                            language = block.detectedLanguage,
                            confidence = block.confidence,
                            candidateText = if (advanceStability) null else existing.candidateText,
                            candidateObservations = if (advanceStability) 0 else existing.candidateObservations,
                            candidateConfidence = if (advanceStability) null else existing.candidateConfidence,
                            missingObservations = if (advanceStability) 0 else existing.missingObservations,
                        )
                    } else {
                        existing.copy(
                            lastSeenMs = nowMs,
                            candidateText = block.text,
                            candidateObservations = candidateObservations,
                            candidateConfidence = block.confidence,
                            missingObservations = 0,
                        )
                    }
                }
            }
            tracks[id] = updated
        }

        // 2) tracks that disappeared (grace period keeps the overlay stable)
        val iterator = tracks.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (matched.containsKey(entry.key)) continue
            if (entry.key in protectedTrackIds) {
                entry.setValue(entry.value.copy(lastSeenMs = nowMs))
                continue
            }
            if (!advanceStability) continue
            val missingCount = entry.value.missingObservations + 1
            val updated = entry.value.copy(missingObservations = missingCount)
            entry.setValue(updated)
            if (missingCount >= CONFIRMED_MISSING_OBSERVATIONS &&
                nowMs - updated.lastSeenMs > config.disappearGraceMs
            ) {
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
                    observations = duplicate.observations + if (advanceStability) 1 else 0,
                    missingObservations = 0,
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
                confidence = block.confidence,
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
                track.observations >= config.stabilityObservations -> true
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
     * Scores how likely [block] represents the same screen region as [track].
     * Combines IoU with containment (intersection / minArea) and text similarity so a paragraph
     * whose bounding box grows/shrinks by a line or shifts slightly keeps its identity.
     */
    private fun matchScore(track: TrackedRegion, block: OcrTextBlock): Float {
        val iou = track.box.iou(block.box)
        if (iou >= config.iouMatchThreshold) {
            val textBonus = if (TextNormalizer.isPracticallySame(track.sourceText, block.text, config.sameTextSimilarity)) 0.25f else 0f
            return iou + textBonus
        }
        val intersection = track.box.intersect(block.box) ?: return 0f
        val minArea = minOf(track.box.area, block.box.area).coerceAtLeast(1L).toFloat()
        val containment = intersection.area.toFloat() / minArea
        if (containment >= 0.75f) return containment * 0.5f
        val sameOrSubset = TextNormalizer.isPracticallySame(track.sourceText, block.text, config.sameTextSimilarity) ||
            isPartialSubset(track.sourceText, block.text) ||
            isPartialSubset(block.text, track.sourceText)
        if (sameOrSubset && (containment >= 0.45f || iou >= 0.08f)) {
            return maxOf(iou, containment * 0.5f) + 0.2f
        }
        return 0f
    }

    private fun isPartialSubset(longer: String, shorter: String): Boolean {
        val longerCompact = TextNormalizer.compact(longer)
        val shorterCompact = TextNormalizer.compact(shorter)
        if (longerCompact.length < 16 || shorterCompact.length < 4) return false
        if (shorterCompact.length >= longerCompact.length) return false
        return longerCompact.contains(shorterCompact)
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
        // Zooming the page changes both width and height, or height dramatically: accept immediately.
        val heightRatio = if (current.height > 0 && measured.height > 0) {
            maxOf(
                measured.height.toFloat() / current.height.toFloat(),
                current.height.toFloat() / measured.height.toFloat(),
            )
        } else 1f
        val widthRatio = if (current.width > 0 && measured.width > 0) {
            maxOf(
                measured.width.toFloat() / current.width.toFloat(),
                current.width.toFloat() / measured.width.toFloat(),
            )
        } else 1f
        val zoomed = (heightRatio > ZOOM_RATIO && widthRatio >= 1.1f) || heightRatio > 1.8f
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
        const val CONFIRMED_MISSING_OBSERVATIONS = 2
    }
}
