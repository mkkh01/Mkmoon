package com.mkkh01.livegametranslator.data

import com.mkkh01.livegametranslator.translation.Languages

enum class TranslationEngineType {
    /** Offline ML Kit model: private, no internet, rough Arabic on long sentences. */
    ON_DEVICE,

    /** Public Google endpoint: clearly better Arabic, needs internet, no API key. */
    GOOGLE_WEB,

    /** LibreTranslate-compatible server owned by the user. */
    REMOTE,
}

enum class OverlayPositionMode { AT_TEXT, TOP_CENTER, BOTTOM_CENTER }

/** All user preferences in one immutable value. */
data class TranslatorSettings(
    val sourceLanguage: String = Languages.AUTO,
    val targetLanguage: String = "ar",
    val textSizeSp: Float = 18f,
    val textColorArgb: Int = 0xFFFFFFFF.toInt(),
    val backgroundAlpha: Float = 0.72f,
    val positionMode: OverlayPositionMode = OverlayPositionMode.AT_TEXT,
    /** Arabic is drawn directly over the English text, hiding it (the in-place behaviour). */
    val coverOriginal: Boolean = true,
    val analysisFps: Int = 3,
    val captureScale: Int = 1,
    val batterySaver: Boolean = false,
    val engine: TranslationEngineType = TranslationEngineType.ON_DEVICE,
    val remoteUrl: String = "",
    val remoteApiKey: String = "",
    /**
     * Heaviest but most compatible mode for games: fewer analyses, no per-region OCR, smaller
     * capture, one translation at a time. Turned on by the user when a game makes the phone
     * struggle (or makes the system kill the capture service).
     */
    val gameMode: Boolean = false,
    val diagnosticsLogging: Boolean = false,
    val showOverlay: Boolean = true,
) {
    /** Battery saver caps the analysis rate instead of changing the pipeline. */
    val effectiveAnalysisFps: Int
        get() = when {
            gameMode -> minOf(analysisFps, 2)
            batterySaver -> minOf(analysisFps, 2)
            else -> analysisFps
        }

    val analysisIntervalMs: Long
        get() = (1000L / effectiveAnalysisFps.coerceIn(MIN_FPS, MAX_FPS)).coerceAtLeast(120L)

    val effectiveCaptureScale: Int
        get() = if (batterySaver || gameMode) maxOf(captureScale, 2) else captureScale

    fun backgroundColorArgb(): Int {
        val alpha = (backgroundAlpha.coerceIn(0f, 1f) * 255).toInt()
        return (alpha shl 24) or (BACKGROUND_RGB and 0x00FFFFFF)
    }

    companion object {
        const val MIN_TEXT_SIZE = 12f
        const val MAX_TEXT_SIZE = 34f
        const val MIN_FPS = 1
        const val MAX_FPS = 8
        const val BACKGROUND_RGB = 0x0E1116
    }
}
