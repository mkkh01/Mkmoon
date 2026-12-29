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
    /** Labels are never narrower/shorter than this fraction of the screen. */
    val minWidthFraction: Float = 0.42f,
    val minHeightFraction: Float = 0.055f,
    val maxWidthFraction: Float = 0.94f,
    val edgeMarginFraction: Float = 0.02f,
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
                    val width = maxOf(original.width, minWidth).coerceAtMost(maxWidth)
                    val height = maxOf(original.height, minHeight)
                    var left = original.centerX - width / 2f
                    var top = original.centerY - height / 2f
                    left = left.coerceIn(margin, (screenW - width - margin).coerceAtLeast(margin))
                    val minTop = insetTopPx + margin
                    top = top.coerceIn(minTop, (bottomLimit - height).coerceAtLeast(minTop))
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
            result.add(
                PlacedLabel(
                    trackId = request.trackId,
                    text = request.text,
                    rect = rect.cloneClamped(screenW, screenH),
                    originalRect = original.cloneClamped(screenW, screenH),
                ),
            )
        }
        return result
    }

    private fun FloatRect.cloneClamped(width: Float, height: Float): FloatRect = FloatRect(
        left = left.coerceIn(0f, width),
        top = top.coerceIn(0f, height),
        right = right.coerceIn(0f, width),
        bottom = bottom.coerceIn(0f, height),
    )
}
