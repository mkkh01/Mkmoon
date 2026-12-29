package com.mkkh01.livegametranslator.pipeline

import android.graphics.Bitmap
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import com.mkkh01.livegametranslator.data.DiagnosticsRepository
import com.mkkh01.livegametranslator.data.TranslatorSettings
import com.mkkh01.livegametranslator.detection.ChangeDetector
import com.mkkh01.livegametranslator.detection.FramePreprocessor
import com.mkkh01.livegametranslator.detection.RegionMerger
import com.mkkh01.livegametranslator.ocr.OcrEngine
import com.mkkh01.livegametranslator.overlay.LabelRequest
import com.mkkh01.livegametranslator.overlay.OverlayLayoutConfig
import com.mkkh01.livegametranslator.overlay.OverlayPositionMapper
import com.mkkh01.livegametranslator.overlay.ScreenMapping
import com.mkkh01.livegametranslator.overlay.TranslationOverlayManager
import com.mkkh01.livegametranslator.translation.Languages
import com.mkkh01.livegametranslator.translation.SourceLanguageDetector
import com.mkkh01.livegametranslator.translation.TranslationRepository
import com.mkkh01.livegametranslator.translation.TranslationRequest
import com.mkkh01.livegametranslator.util.Logx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * The continuous translation engine:
 *
 * frame -> downscale/luma -> change detection -> OCR of changed regions only ->
 * text tracking (revision ids, de-duplication) -> translation (cache + engine) ->
 * overlay rendering.
 *
 * Frames are processed on a single worker coroutine with a conflated channel (capacity 1,
 * DROP_OLDEST) so the pipeline can never queue stale work.
 */
class TranslationPipeline(
    private val ocrEngine: OcrEngine,
    private val translationRepository: TranslationRepository,
    private val languageDetector: SourceLanguageDetector,
    private val overlayManager: TranslationOverlayManager,
    private val diagnostics: DiagnosticsRepository,
    private val settings: StateFlow<TranslatorSettings>,
    private val scope: CoroutineScope,
) {
    private val tracker = TextRegionTracker()
    private val changeDetector = ChangeDetector()
    private val frames = Channel<FrameSnapshot>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val translationSemaphore = Semaphore(2)

    private var worker: Job? = null
    private var pixelBuffer: IntArray? = null
    private var lumaBuffer: ByteArray? = null

    @Volatile
    private var running = false

    @Volatile
    private var paused = false

    @Volatile
    private var lastFrameWidth = 0

    @Volatile
    private var lastFrameHeight = 0

    fun start() {
        if (running) return
        running = true
        worker = scope.launch(Dispatchers.Default) { consumeFrames() }
    }

    fun pause() {
        paused = true
        tracker.clear()
        changeDetector.reset()
        overlayManager.clearTranslations()
    }

    fun resume() {
        paused = false
        changeDetector.requestFullFrame()
    }

    fun stop() {
        running = false
        worker?.cancel()
        worker = null
        paused = false
        while (true) {
            val pending = frames.tryReceive().getOrNull() ?: break
            if (!pending.bitmap.isRecycled) pending.bitmap.recycle()
        }
        tracker.clear()
        overlayManager.clearTranslations()
    }

    /** Called from the capture layer. Never blocks the caller. */
    fun submit(frame: FrameSnapshot) {
        if (!running || paused) {
            if (!frame.bitmap.isRecycled) frame.bitmap.recycle()
            return
        }
        val queued = frames.trySend(frame)
        if (queued.isSuccess) return
        // Channel full: drop the oldest frame, keep the newest one.
        frames.tryReceive().getOrNull()?.let { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
        if (frames.trySend(frame).isFailure) {
            if (!frame.bitmap.isRecycled) frame.bitmap.recycle()
            diagnostics.onFrameSkipped()
        } else {
            diagnostics.onFrameSkipped()
        }
    }

    fun prepareModels() {
        val current = settings.value
        scope.launch(Dispatchers.IO) {
            try {
                translationRepository.prepare(current.sourceLanguage, current.targetLanguage)
            } catch (error: Throwable) {
                diagnostics.log("model preparation failed: ${error.message}")
            }
        }
    }

    private suspend fun consumeFrames() {
        for (frame in frames) {
            if (!running) {
                recycle(frame.bitmap)
                break
            }
            if (paused) {
                recycle(frame.bitmap)
                continue
            }
            try {
                process(frame)
            } catch (error: Throwable) {
                Logx.e("pipeline frame failed", error)
                diagnostics.onError(error.message ?: "pipeline error")
            } finally {
                recycle(frame.bitmap)
            }
        }
    }

    private suspend fun process(frame: FrameSnapshot) {
        val currentSettings = settings.value
        val bitmap = frame.bitmap
        if (bitmap.isRecycled) return

        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return
        lastFrameWidth = width
        lastFrameHeight = height

        val pixels = pixelBuffer?.takeIf { it.size == width * height } ?: IntArray(width * height)
        pixelBuffer = pixels
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val detectionScale = if (currentSettings.batterySaver) 3 else 2
        val luma = FramePreprocessor.toLuma(pixels, width, height, detectionScale, lumaBuffer)
        lumaBuffer = luma.pixels

        val regions = changeDetector.detect(luma)
        diagnostics.onFrameAnalyzed()
        if (regions.isEmpty()) return
        diagnostics.onRegionsChanged(regions.size)

        val merged = RegionMerger.merge(regions, maxGapPx = 16)
        val ocrStarted = System.currentTimeMillis()
        val blocks = ocrEngine.recognizeRegions(bitmap, merged)
        diagnostics.onOcrTime(System.currentTimeMillis() - ocrStarted)
        if (blocks.isEmpty()) return
        diagnostics.onTextsDetected(blocks.size)

        val resolved = resolveLanguages(blocks, currentSettings)
        val now = System.currentTimeMillis()
        val update = tracker.update(resolved, now)
        if (update.staleTranslationsDropped > 0) {
            diagnostics.onStaleDropped(update.staleTranslationsDropped)
        }

        renderOverlay(settings.value)

        for (track in update.translatable) {
            requestTranslation(track, settings.value)
        }
    }

    private suspend fun resolveLanguages(
        blocks: List<OcrTextBlock>,
        currentSettings: TranslatorSettings,
    ): List<OcrTextBlock> {
        val source = currentSettings.sourceLanguage
        if (source != Languages.AUTO) return blocks.map { it.copy(detectedLanguage = source) }
        return blocks.map { block ->
            val detected = runCatching { languageDetector.detect(block.text) }.getOrNull()
            block.copy(detectedLanguage = detected ?: Languages.guessFromScript(block.text))
        }
    }

    private fun requestTranslation(track: TrackedRegion, currentSettings: TranslatorSettings) {
        tracker.markRequested(track.id, track.revision)
        val sourceLanguage = track.language ?: currentSettings.sourceLanguage
        if (sourceLanguage == Languages.AUTO) {
            diagnostics.onTranslationFailure("SOURCE_LANGUAGE_UNRESOLVED")
            return
        }
        scope.launch(Dispatchers.IO) {
            translationSemaphore.withPermit {
                try {
                    val context = tracker.snapshot()
                        .filter { it.id != track.id }
                        .map { it.sourceText }
                        .take(3)
                    val result = translationRepository.translate(
                        TranslationRequest(
                            text = track.sourceText,
                            sourceLanguage = sourceLanguage,
                            targetLanguage = currentSettings.targetLanguage,
                            context = context,
                        ),
                    )
                    when (tracker.applyTranslation(track.id, track.revision, result.text)) {
                        ApplyOutcome.APPLIED -> {
                            diagnostics.onTranslationApplied()
                            renderOverlay(settings.value)
                        }

                        ApplyOutcome.STALE, ApplyOutcome.UNKNOWN -> {
                            diagnostics.onStaleDropped()
                        }
                    }
                } catch (error: Throwable) {
                    Logx.w("translation failed: ${error.message}")
                    diagnostics.onTranslationFailure(error.message ?: "unknown")
                    tracker.failTranslation(track.id, track.revision, System.currentTimeMillis())
                }
            }
        }
    }

    private fun renderOverlay(currentSettings: TranslatorSettings) {
        val visible = tracker.snapshot().filter { it.hasTranslation }
        if (visible.isEmpty()) {
            overlayManager.render(emptyList(), currentSettings)
            return
        }
        if (lastFrameWidth <= 0 || lastFrameHeight <= 0) return
        val (screenWidth, screenHeight) = overlayManager.screenSize()
        val mapping = ScreenMapping(
            captureWidth = lastFrameWidth,
            captureHeight = lastFrameHeight,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
        )
        val placed = OverlayPositionMapper.place(
            labels = visible.map { LabelRequest(it.id, it.translatedText.orEmpty(), it.box) },
            mapping = mapping,
            config = OverlayLayoutConfig(positionMode = currentSettings.positionMode),
        )
        overlayManager.render(placed, currentSettings)
    }

    private fun recycle(bitmap: Bitmap) {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}
