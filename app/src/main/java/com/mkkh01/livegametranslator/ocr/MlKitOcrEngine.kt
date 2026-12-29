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
 * ML Kit on-device text recognition (bundled Latin model).
 *
 * Notes / known limits (documented for the user, see docs/LIMITATIONS.md):
 *  - the bundled Latin model covers English and other Latin-script languages;
 *  - ML Kit text recognition does not support the Arabic script, so Arabic *source* text is
 *    not recognised. Arabic as a *target* language is fully supported;
 *  - text rendered inside pictures/videos can be missed, and stylised game fonts reduce
 *    accuracy.
 */
class MlKitOcrEngine(
    private val minRegionSidePx: Int = 24,
) : OcrEngine {

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override suspend fun recognize(image: Bitmap, region: Box?): List<OcrTextBlock> =
        withContext(Dispatchers.Default) {
            val safeRegion = region
                ?.let { it.intersect(Box.ofSize(image.width, image.height)) }
                ?.takeIf { it.width >= minRegionSidePx && it.height >= minRegionSidePx }

            val bitmapToRecognize = if (safeRegion == null) {
                image
            } else {
                Bitmap.createBitmap(image, safeRegion.left, safeRegion.top, safeRegion.width, safeRegion.height)
            }
            val offsetX = safeRegion?.left ?: 0
            val offsetY = safeRegion?.top ?: 0
            try {
                val input = InputImage.fromBitmap(bitmapToRecognize, 0)
                val visionText = recognizer.process(input).awaitResult()
                visionText.textBlocks.mapNotNull { block ->
                    val rect = block.boundingBox ?: return@mapNotNull null
                    val text = TextNormalizer.normalize(block.text)
                    if (text.isEmpty()) return@mapNotNull null
                    OcrTextBlock(
                        text = text,
                        box = Box(
                            left = rect.left + offsetX,
                            top = rect.top + offsetY,
                            right = rect.right + offsetX,
                            bottom = rect.bottom + offsetY,
                        ).clampTo(image.width, image.height),
                        lines = block.lines.mapNotNull { line ->
                            val lineRect = line.boundingBox ?: return@mapNotNull null
                            OcrLine(
                                text = TextNormalizer.normalize(line.text),
                                box = Box(
                                    left = lineRect.left + offsetX,
                                    top = lineRect.top + offsetY,
                                    right = lineRect.right + offsetX,
                                    bottom = lineRect.bottom + offsetY,
                                ).clampTo(image.width, image.height),
                            )
                        },
                    )
                }
            } finally {
                if (bitmapToRecognize !== image && !bitmapToRecognize.isRecycled) {
                    bitmapToRecognize.recycle()
                }
            }
        }

    override fun close() {
        recognizer.close()
    }
}
