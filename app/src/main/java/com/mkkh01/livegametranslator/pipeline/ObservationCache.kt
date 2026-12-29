package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.OcrTextBlock

/**
 * Keeps the last OCR result so the text tracker can be updated on *every* frame, including
 * frames where nothing changed on screen.
 *
 * Why this exists: a static dialogue box (or a PDF page that is not scrolling) never produces
 * "changed regions", so no new OCR runs. Without re-feeding the last known blocks, the tracker
 * would never reach its stability threshold and nothing would ever be translated.
 *
 * Rules:
 *  - a frame with changed regions always replaces the cache (even with an empty result, so that
 *    text that disappeared stops being reported as visible),
 *  - a frame without changed regions re-uses the cache.
 */
class ObservationCache {

    private var last: List<OcrTextBlock> = emptyList()

    fun onAnalyzed(regionsChanged: Boolean, blocks: List<OcrTextBlock>): List<OcrTextBlock> {
        if (regionsChanged) last = blocks
        return last
    }

    fun clear() {
        last = emptyList()
    }

    val size: Int get() = last.size
}
