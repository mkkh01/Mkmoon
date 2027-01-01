package com.mkkh01.livegametranslator.ocr

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrLine
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import com.mkkh01.livegametranslator.util.awaitResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ML Kit on-device text recognition (bundled Latin model, offline).
 *
 * Known limits (see docs/LIMITATIONS.md):
 *  - no Arabic-script OCR: translation direction is foreign -> Arabic,
 *  - very small or heavily stylised text is harder to read; the engine upscales small crops
 *    before recognition to help with that.
 */
class MlKitOcrEngine(
    private val minRegionSidePx: Int = 14,
    /** Whole-frame passes are downscaled to this width: ML Kit does not need more and it is 2x faster. */
    private val maxInputWidth: Int = 1_280,
    /** Hard cap on the pixels handed to ML Kit, which keeps memory/CPU flat on big phones. */
    private val maxInputPixels: Long = 2_600_000L,
    /** Crops narrower than this are enlarged before recognition (small dialogue / UI text). */
    private val upscaleThresholdPx: Int = 900,
    private val maxUpscale: Int = 3,
) : OcrEngine {

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override suspend fun recognize(image: Bitmap, region: Box?): List<OcrTextBlock> =
        withContext(Dispatchers.Default) {
            if (image.isRecycled) return@withContext emptyList()

            val safeRegion = region
                ?.intersect(Box.ofSize(image.width, image.height))
                ?.takeIf { it.width >= minRegionSidePx && it.height >= minRegionSidePx }

            var crop: Bitmap? = null
            var scaled: Bitmap? = null
            try {
                val base = if (safeRegion == null) {
                    image
                } else {
                    Bitmap.createBitmap(image, safeRegion.left, safeRegion.top, safeRegion.width, safeRegion.height)
                        .also { crop = it }
                }

                // Enlarge *crops* (small dialogue text) but never beyond a fixed pixel budget:
                // upscaling a large crop 3x used to allocate tens of MB and killed the process
                // while a game was running.
                val upscale = computeUpscale(base)
                // Shrink whole-frame input: ML Kit does not need more than ~1280 px of width.
                val shrink = if (safeRegion == null && base.width > maxInputWidth) {
                    base.width.toFloat() / maxInputWidth.toFloat()
                } else {
                    1f
                }
                val target = when {
                    shrink > 1f -> Bitmap.createScaledBitmap(
                        base,
                        (base.width / shrink).toInt().coerceAtLeast(1),
                        (base.height / shrink).toInt().coerceAtLeast(1),
                        true,
                    ).also { scaled = it }

                    upscale > 1 -> Bitmap.createScaledBitmap(
                        base,
                        base.width * upscale,
                        base.height * upscale,
                        true,
                    ).also { scaled = it }

                    else -> base
                }
                val scaleX = target.width.toFloat() / base.width.toFloat()
                val scaleY = target.height.toFloat() / base.height.toFloat()

                val offsetX = safeRegion?.left ?: 0
                val offsetY = safeRegion?.top ?: 0
                val input = InputImage.fromBitmap(target, 0)
                val visionText = recognizer.process(input).awaitResult()

                visionText.textBlocks.mapNotNull { block ->
                    val rect = block.boundingBox ?: return@mapNotNull null
                    val text = TextNormalizer.normalize(block.text)
                    if (text.isEmpty()) return@mapNotNull null
                    val sanitized = TextNormalizer.sanitizeForTranslation(text)
                    if (!TextNormalizer.isPlausibleLanguageText(sanitized) ||
                        !TextNormalizer.isTranslatable(sanitized)
                    ) return@mapNotNull null
                    val lines = block.lines.mapNotNull { line ->
                        val lineRect = line.boundingBox ?: return@mapNotNull null
                        OcrLine(
                            text = TextNormalizer.normalize(line.text),
                            box = toSourceBox(
                                lineRect.left, lineRect.top, lineRect.right, lineRect.bottom,
                                scaleX, scaleY, offsetX, offsetY, image,
                            ),
                            confidence = line.confidence,
                        )
                    }
                    val confidence = lines
                        .map { it.confidence }
                        .filterNotNull()
                        .filter { it in 0f..1f }
                        .takeIf { it.isNotEmpty() }
                        ?.average()
                        ?.toFloat()
                    OcrTextBlock(
                        text = sanitized,
                        box = toSourceBox(
                            rect.left, rect.top, rect.right, rect.bottom,
                            scaleX, scaleY, offsetX, offsetY, image,
                        ),
                        lines = lines,
                        confidence = confidence,
                    )
                }
            } finally {
                // Recycle only the bitmaps this method created, never the caller's frame.
                scaled?.takeIf { it !== image }?.let { if (!it.isRecycled) it.recycle() }
                crop?.let { if (!it.isRecycled) it.recycle() }
            }
        }

    private fun computeUpscale(base: Bitmap): Int {
        if (maxUpscale <= 1) return 1
        if (base.width >= upscaleThresholdPx) return 1
        var factor = maxUpscale
        while (factor > 1) {
            val pixels = base.width.toLong() * factor * base.height.toLong() * factor
            if (pixels <= maxInputPixels) return factor
            factor--
        }
        return 1
    }

    private fun toSourceBox(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        scaleX: Float,
        scaleY: Float,
        offsetX: Int,
        offsetY: Int,
        image: Bitmap,
    ): Box = Box(
        left = (left / scaleX).toInt() + offsetX,
        top = (top / scaleY).toInt() + offsetY,
        right = (right / scaleX).toInt() + offsetX,
        bottom = (bottom / scaleY).toInt() + offsetY,
    ).clampTo(image.width, image.height)

    override fun close() {
        recognizer.close()
    }
}
