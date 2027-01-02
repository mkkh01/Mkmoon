package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import com.mkkh01.livegametranslator.overlay.OverlayPositionMapper
import com.mkkh01.livegametranslator.overlay.PlacedLabel
import com.mkkh01.livegametranslator.overlay.ScreenMapping
import com.mkkh01.livegametranslator.ocr.TextNormalizer

data class SelfCaptureFilterResult(
    val blocks: List<OcrTextBlock>,
    val protectedTrackIds: Set<Long>,
    val excludedCount: Int,
)

/** Removes only OCR that matches translated text inside the actual rendered overlay rectangle. */
object SelfCaptureFilter {

    fun filter(
        blocks: List<OcrTextBlock>,
        displayedLabels: List<PlacedLabel>,
        mapping: ScreenMapping,
        sourceTexts: Map<Long, String>,
    ): SelfCaptureFilterResult {
        if (blocks.isEmpty() || displayedLabels.isEmpty()) {
            return SelfCaptureFilterResult(blocks, emptySet(), 0)
        }
        val excludedIds = LinkedHashSet<Long>()
        var excludedCount = 0
        val retained = blocks.filter { block ->
            val screenBox = OverlayPositionMapper.mapBox(block.box, mapping)
            val capturedLabel = displayedLabels.firstOrNull { label ->
                val sourceText = sourceTexts[label.trackId]
                sourceText != null &&
                    !TextNormalizer.isPracticallySame(sourceText, label.text, MIN_TEXT_SIMILARITY) &&
                    TextNormalizer.isPracticallySame(label.text, block.text, MIN_TEXT_SIMILARITY) &&
                    overlapRatio(screenBox, label.rect) >= MIN_OVERLAY_OVERLAP
            }
            if (capturedLabel == null) {
                true
            } else {
                excludedIds.add(capturedLabel.trackId)
                excludedCount++
                false
            }
        }
        return SelfCaptureFilterResult(retained, excludedIds, excludedCount)
    }

    private fun overlapRatio(
        a: com.mkkh01.livegametranslator.core.model.FloatRect,
        b: com.mkkh01.livegametranslator.core.model.FloatRect,
    ): Float {
        val width = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f)
        val height = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
        val intersection = width * height
        val smallest = minOf(a.width * a.height, b.width * b.height)
        return if (smallest <= 0f) 0f else intersection / smallest
    }

    private const val MIN_TEXT_SIMILARITY = 0.90f
    private const val MIN_OVERLAY_OVERLAP = 0.55f
}
