package com.mkkh01.livegametranslator.ocr

import android.graphics.Bitmap
import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrTextBlock

/**
 * OCR abstraction: the rest of the app never depends on a concrete engine, so ML Kit can be
 * replaced (Tesseract / PaddleOCR) without touching the pipeline.
 */
interface OcrEngine {
    /** Recognises the full image or the given region of it (coordinates in image pixels). */
    suspend fun recognize(image: Bitmap, region: Box? = null): List<OcrTextBlock>

    /** Recognises several regions; default implementation is sequential. */
    suspend fun recognizeRegions(image: Bitmap, regions: List<Box>): List<OcrTextBlock> {
        if (regions.isEmpty()) return recognize(image, null)
        val result = ArrayList<OcrTextBlock>()
        for (region in regions) result.addAll(recognize(image, region))
        return result
    }

    fun close() = Unit
}
