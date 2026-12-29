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

                // Only enlarge *crops*: a whole-frame pass is already at native resolution and
                // blowing it up would just cost time and memory.
                val upscale = if (safeRegion != null && base.width < upscaleThresholdPx && maxUpscale > 1) {
                    maxUpscale
                } else {
                    1
                }
                val target = if (upscale > 1) {
                    Bitmap.createScaledBitmap(base, base.width * upscale, base.height * upscale, true)
                        .also { scaled = it }
                } else {
                    base
                }

                val offsetX = safeRegion?.left ?: 0
                val offsetY = safeRegion?.top ?: 0
                val input = InputImage.fromBitmap(target, 0)
                val visionText = recognizer.process(input).awaitResult()

                visionText.textBlocks.mapNotNull { block ->
                    val rect = block.boundingBox ?: return@mapNotNull null
                    val text = TextNormalizer.normalize(block.text)
                    if (text.isEmpty()) return@mapNotNull null
                    OcrTextBlock(
                        text = text,
                        box = toSourceBox(rect.left, rect.top, rect.right, rect.bottom, upscale, offsetX, offsetY, image),
                        lines = block.lines.mapNotNull { line ->
                            val lineRect = line.boundingBox ?: return@mapNotNull null
                            OcrLine(
                                text = TextNormalizer.normalize(line.text),
                                box = toSourceBox(
                                    lineRect.left,
                                    lineRect.top,
                                    lineRect.right,
                                    lineRect.bottom,
                                    upscale,
                                    offsetX,
                                    offsetY,
                                    image,
                                ),
                            )
                        },
                    )
                }
            } finally {
                // Recycle only the bitmaps this method created, never the caller's frame.
                scaled?.takeIf { it !== image }?.let { if (!it.isRecycled) it.recycle() }
                crop?.let { if (!it.isRecycled) it.recycle() }
            }
        }

    private fun toSourceBox(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        upscale: Int,
        offsetX: Int,
        offsetY: Int,
        image: Bitmap,
    ): Box = Box(
        left = left / upscale + offsetX,
        top = top / upscale + offsetY,
        right = right / upscale + offsetX,
        bottom = bottom / upscale + offsetY,
    ).clampTo(image.width, image.height)

    override fun close() {
        recognizer.close()
    }
}
