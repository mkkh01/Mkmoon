package com.mkkh01.livegametranslator.overlay

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.FloatRect
import com.mkkh01.livegametranslator.data.OverlayPositionMode

/** Relationship between the captured frame and the real screen. */
data class ScreenMapping(
    val captureWidth: Int,
    val captureHeight: Int,
    val screenWidth: Int,
    val screenHeight: Int,
) {
    val scaleX: Float
        get() = if (captureWidth <= 0) 1f else screenWidth.toFloat() / captureWidth.toFloat()

    val scaleY: Float
        get() = if (captureHeight <= 0) 1f else screenHeight.toFloat() / captureHeight.toFloat()

    companion object {
        val IDENTITY = ScreenMapping(1, 1, 1, 1)
    }
}

data class LabelRequest(
    val trackId: Long,
    val text: String,
    /** Bounding box in captured-frame coordinates. */
    val box: Box,
)

data class PlacedLabel(
    val trackId: Long,
    val text: String,
    /** Final rectangle in screen pixels (including insets handling). */
    val rect: FloatRect,
    /** Rectangle of the original text on screen (used to dim it when requested). */
    val originalRect: FloatRect,
)

data class OverlayLayoutConfig(
    val positionMode: OverlayPositionMode = OverlayPositionMode.AT_TEXT,
    /** Only used by the stacked bands (TOP_CENTER / BOTTOM_CENTER). */
    val minWidthFraction: Float = 0.42f,
    val minHeightFraction: Float = 0.055f,
    val maxWidthFraction: Float = 0.94f,
    val edgeMarginFraction: Float = 0.02f,
    /**
     * AT_TEXT only: horizontal growth as a fraction of the box width (0 = exactly the English box).
     * Kept at 0 on purpose: the Arabic must sit on the English, not around it.
     */
    val atTextGrowFraction: Float = 0f,
    /** Screen fraction used as the smallest readable label height. */
    val atTextMinHeightFraction: Float = 0.022f,
    /**
     * A label that overlaps an already placed label by more than this fraction is dropped instead
     * of being moved: one translation per spot, never two boxes fighting over the same pixels.
     */
    val maxOverlapRatio: Float = 0.35f,
    /** Vertical start of the stacked "top" band. */
    val topBandFraction: Float = 0.05f,
    /** Vertical start of the stacked "bottom" band. */
    val bottomBandFraction: Float = 0.68f,
    val stackGapFraction: Float = 0.008f,
)

/**
 * Converts OCR bounding boxes (capture space) into overlay rectangles (screen space).
 * Pure Kotlin: unit tested without an emulator.
 */
object OverlayPositionMapper {

    fun mapBox(box: Box, mapping: ScreenMapping): FloatRect = FloatRect(
        left = box.left * mapping.scaleX,
        top = box.top * mapping.scaleY,
        right = box.right * mapping.scaleX,
        bottom = box.bottom * mapping.scaleY,
    )

    fun place(
        labels: List<LabelRequest>,
        mapping: ScreenMapping,
        config: OverlayLayoutConfig = OverlayLayoutConfig(),
        insetTopPx: Float = 0f,
        insetBottomPx: Float = 0f,
    ): List<PlacedLabel> {
        if (labels.isEmpty()) return emptyList()
        val screenW = mapping.screenWidth.toFloat()
        val screenH = mapping.screenHeight.toFloat()
        if (screenW <= 0f || screenH <= 0f) return emptyList()

        val margin = screenW * config.edgeMarginFraction
        val minWidth = screenW * config.minWidthFraction
        val maxWidth = screenW * config.maxWidthFraction
        val minHeight = screenH * config.minHeightFraction
        val gap = screenH * config.stackGapFraction
        val bottomLimit = screenH - insetBottomPx - margin

        val result = ArrayList<PlacedLabel>(labels.size)
        var stackIndex = 0

        for (request in labels.sortedBy { it.box.top }) {
            val original = mapBox(request.box, mapping)

            val rect = when (config.positionMode) {
                OverlayPositionMode.AT_TEXT -> {
                    // Exactly the English box: same left, same top, same width. Height only ever
                    // grows DOWNWARDS when the line is too short to hold readable Arabic, so the
                    // label can never jump up and down between passes.
                    val growX = original.width * config.atTextGrowFraction
                    val minReadable = screenH * config.atTextMinHeightFraction
                    val height = maxOf(original.height, minReadable)
                    val width = (original.width + growX * 2f).coerceAtMost(maxWidth).coerceAtLeast(1f)
                    val left = (original.left - growX)
                        .coerceIn(margin, (screenW - width - margin).coerceAtLeast(margin))
                    val top = original.top
                        .coerceIn(insetTopPx + margin, (bottomLimit - height).coerceAtLeast(insetTopPx + margin))
                    FloatRect(left, top, left + width, top + height)
                }

                OverlayPositionMode.TOP_CENTER -> {
                    val width = (screenW - margin * 2f).coerceAtMost(maxWidth)
                    val height = minHeight
                    val top = insetTopPx + screenH * config.topBandFraction +
                        stackIndex * (height + gap)
                    stackIndex++
                    FloatRect(
                        (screenW - width) / 2f,
                        top.coerceAtMost(bottomLimit - height),
                        (screenW + width) / 2f,
                        (top + height).coerceAtMost(bottomLimit),
                    )
                }

                OverlayPositionMode.BOTTOM_CENTER -> {
                    val width = (screenW - margin * 2f).coerceAtMost(maxWidth)
                    val height = minHeight
                    val top = screenH * config.bottomBandFraction + stackIndex * (height + gap)
                    stackIndex++
                    FloatRect(
                        (screenW - width) / 2f,
                        top.coerceAtMost(bottomLimit - height),
                        (screenW + width) / 2f,
                        (top + height).coerceAtMost(bottomLimit),
                    )
                }
            }
            val clamped = rect.cloneClamped(screenW, screenH)
            if (config.positionMode == OverlayPositionMode.AT_TEXT &&
                overlapsExisting(result, clamped, config.maxOverlapRatio)
            ) {
                // Same spot already carries a translation: never stack a second one on top.
                continue
            }
            result.add(
                PlacedLabel(
                    trackId = request.trackId,
                    text = request.text,
                    rect = clamped,
                    originalRect = original.cloneClamped(screenW, screenH),
                ),
            )
        }
        return result
    }

    private fun overlapsExisting(placed: List<PlacedLabel>, candidate: FloatRect, maxRatio: Float): Boolean =
        placed.any { existing -> overlapRatio(existing.rect, candidate) > maxRatio }

    private fun overlapRatio(a: FloatRect, b: FloatRect): Float {
        val left = maxOf(a.left, b.left)
        val top = maxOf(a.top, b.top)
        val right = minOf(a.right, b.right)
        val bottom = minOf(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f
        val intersection = (right - left) * (bottom - top)
        val smallest = minOf(a.width * a.height, b.width * b.height)
        return if (smallest <= 0f) 0f else intersection / smallest
    }

    private fun FloatRect.cloneClamped(width: Float, height: Float): FloatRect = FloatRect(
        left = left.coerceIn(0f, width),
        top = top.coerceIn(0f, height),
        right = right.coerceIn(0f, width),
        bottom = bottom.coerceIn(0f, height),
    )
}
