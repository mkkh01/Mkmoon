package com.mkkh01.livegametranslator.core.model

/** One OCR line, kept for multi-line dialogue support and future line-aware rendering. */
data class OcrLine(
    val text: String,
    val box: Box,
    val confidence: Float? = null,
)

/** A text block returned by an [com.mkkh01.livegametranslator.ocr.OcrEngine]. */
data class OcrTextBlock(
    val text: String,
    val box: Box,
    val lines: List<OcrLine> = emptyList(),
    val confidence: Float? = null,
    val detectedLanguage: String? = null,
)
