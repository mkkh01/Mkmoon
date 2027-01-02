package com.mkkh01.livegametranslator.pipeline

import android.graphics.Bitmap
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import com.mkkh01.livegametranslator.data.DiagnosticsRepository
import com.mkkh01.livegametranslator.data.TranslatorSettings
import com.mkkh01.livegametranslator.detection.ChangeDetector
import com.mkkh01.livegametranslator.detection.FramePreprocessor
import com.mkkh01.livegametranslator.detection.RegionMerger
import com.mkkh01.livegametranslator.detection.SceneChangeDetector
import com.mkkh01.livegametranslator.ocr.OcrEngine
import com.mkkh01.livegametranslator.ocr.ParagraphMerger
import com.mkkh01.livegametranslator.ocr.TextNormalizer
import com.mkkh01.livegametranslator.overlay.LabelRequest
import com.mkkh01.livegametranslator.overlay.OverlayLayoutConfig
import com.mkkh01.livegametranslator.overlay.OverlayPositionMapper
import com.mkkh01.livegametranslator.overlay.ScreenMapping
import com.mkkh01.livegametranslator.overlay.TranslationOverlayManager
import com.mkkh01.livegametranslator.translation.Languages
import com.mkkh01.livegametranslator.translation.SourceLanguageDetector
import com.mkkh01.livegametranslator.core.logging.SystemLog
import com.mkkh01.livegametranslator.overlay.OverlaySignature
import com.mkkh01.livegametranslator.translation.TranslationException
import com.mkkh01.livegametranslator.translation.TranslationRepository
import com.mkkh01.livegametranslator.translation.TranslationRequest
import com.mkkh01.livegametranslator.translation.TranslationRequestIdentity
import com.mkkh01.livegametranslator.util.Logx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID

/**
 * The continuous translation engine:
 *
 * frame -> downscale/luma -> change detection -> OCR (changed regions *and* periodic
 * whole-screen passes) -> text tracking (revision ids, de-duplication) -> translation
 * (cache + engine) -> overlay rendering.
 *
 * Two invariants that took three releases to get right:
 *  1. the text tracker is updated on **every** frame, so a static screen still reaches its
 *     stability threshold (1.0.1),
 *  2. OCR of the whole screen happens at a fixed interval even when nothing changes, so a PDF
 *     page, a menu or the app drawer is read repeatedly instead of once (1.0.4).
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
    /** Application-level scope, kept for API compatibility. The pipeline runs on [sessionScope]. */
    private val scope: CoroutineScope,
    /** Surfaces translation failures to the user (toast/notification) instead of failing silently. */
    private val onUserFacingError: (String) -> Unit = {},
    /** Whole-screen re-scan period; also the upper bound on how stale a static page can be. */
    private val scanScheduler: ScanScheduler = ScanScheduler(),
    /** Adaptive pacing: slows the capture rate down when OCR cannot keep up. */
    private val loadGovernor: LoadGovernor = LoadGovernor(),
) {
    /**
     * Session-owned lifecycle: the worker loop and every translation job run here, and
     * [stop] cancels the whole scope so obsolete results cannot be applied to a new session.
     */
    private val sessionJob = SupervisorJob()
    private val sessionScope = CoroutineScope(sessionJob + Dispatchers.Default)
    private val sessionId = UUID.randomUUID().toString()
    @Volatile
    private var sceneJob = SupervisorJob(sessionJob)
    @Volatile
    private var translationScope = CoroutineScope(sceneJob + Dispatchers.Default)

    private val tracker = TextRegionTracker()
    private val changeDetector = ChangeDetector()
    private val sceneDetector = SceneChangeDetector()
    private val observationCache = ObservationCache()
    private val regionCooldown = RegionScanCooldown()
    private val frames = Channel<FrameSnapshot>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val translationSemaphore = Semaphore(MAX_CONCURRENT_TRANSLATIONS)
    private val gameModeSemaphore = Semaphore(1)

    @Volatile
    private var gameModeActive: Boolean? = null

    private var worker: Job? = null
    private var pixelBuffer: IntArray? = null
    private var lumaBuffer: ByteArray? = null

    /** Guarantees a single OCR pass at a time: a busy game must not pile up work (1.0.5 crash fix). */
    private val ocrBusy = AtomicBoolean(false)
    private val translationJobsInFlight = AtomicInteger(0)

    /** Cached OCR->language mapping; language identification on 40 blocks per frame is wasteful. */
    private val languageCache = HashMap<String, String>()

    /** Normalized (punctuation/whitespace-insensitive) translation reuse for minor OCR jitter. */
    private val stableTranslations = HashMap<String, String>()

    @Volatile
    private var running = false

    @Volatile
    private var paused = false

    /** Translations are held back until the model is downloaded and warmed up (see prepareModels). */
    @Volatile
    private var modelsReady = false

    @Volatile
    private var lastFrameWidth = 0

    @Volatile
    private var lastFrameHeight = 0

    private var lastRenderAtMs = 0L
    private var lastRenderSignature = ""

    fun start() {
        if (running) return
        running = true
        worker = sessionScope.launch(Dispatchers.Default) { consumeFrames() }
    }

    fun pause() {
        paused = true
        startNewSceneScope()
        tracker.clear()
        sceneDetector.reset()
        changeDetector.reset()
        observationCache.clear()
        regionCooldown.clear()
        scanScheduler.reset()
        overlayManager.clearTranslations()
    }

    fun resume() {
        paused = false
        changeDetector.requestFullFrame()
        scanScheduler.requestFullScan()
    }

    fun stop() {
        running = false
        worker?.cancel()
        worker = null
        // Cancel every in-flight translation of this session: results from a dead session must
        // never be applied to the next one, and no job may leak past the session.
        sessionJob.cancel()
        paused = false
        sceneDetector.reset()
        while (true) {
            val pending = frames.tryReceive().getOrNull() ?: break
            if (!pending.bitmap.isRecycled) pending.bitmap.recycle()
        }
        tracker.clear()
        observationCache.clear()
        regionCooldown.clear()
        stableTranslations.clear()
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

    /**
     * Downloads the offline model and runs one throw-away translation, so the first real line of
     * dialogue is not delayed by model initialisation (measured at 26 s on a cold model in 1.0.3).
     */
    fun prepareModels() {
        if (modelsReady) return
        val current = settings.value
        sessionScope.launch(Dispatchers.IO) {
            var failure: String? = null
            var prepared = false
            try {
                translationRepository.prepare(current.sourceLanguage, current.targetLanguage)
                prepared = true
                val warmUpSource = if (current.sourceLanguage == Languages.AUTO) "en" else current.sourceLanguage
                if (!sameLanguage(warmUpSource, current.targetLanguage)) {
                    try {
                        translationRepository.translate(
                            TranslationRequest(
                                text = WARM_UP_SENTENCE,
                                sourceLanguage = warmUpSource,
                                targetLanguage = current.targetLanguage,
                            ),
                        )
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        failure = error.message
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                failure = error.message
                diagnostics.log("model preparation failed: ${error.message}")
            } finally {
                // Even on failure the pipeline must start requesting translations: the engine then
                // reports the real error (no network, unsupported pair) to the user instead of the
                // app silently showing nothing.
                if (sessionJob.isActive) {
                    modelsReady = true
                    diagnostics.onModelsReady(prepared)
                    if (failure != null) {
                        diagnostics.onTranslationFailure(failure ?: "MODEL_PREPARE_FAILED")
                    }
                }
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
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (outOfMemory: OutOfMemoryError) {
                // Never let a big game kill the whole app: drop the buffers we can rebuild.
                Logx.e("out of memory in pipeline, shedding buffers", outOfMemory)
                pixelBuffer = null
                lumaBuffer = null
                startNewSceneScope()
                tracker.clear()
                observationCache.clear()
                changeDetector.reset()
                scanScheduler.reset()
                diagnostics.onError("ذاكرة غير كافية: تم تحرير المخازن وإعادة البدء")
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
        if (regions.isNotEmpty()) diagnostics.onRegionsChanged(regions.size)

        applyModeSwitch(currentSettings)
        // Page turn / zoom / other app: the old translations are worthless, drop them at once and
        // re-read the screen immediately instead of waiting for the next scheduled pass.
        val newScene = sceneDetector.isNewScene(luma)
        SystemLog.i(SystemLog.TAG_SCENE, "scan regions=${regions.size} scene=$newScene")
        if (newScene) {
            startNewSceneScope(sceneChange = true)
            lastRenderSignature = ""
            SystemLog.i(SystemLog.TAG_SCENE, "new scene: clearing translations and re-reading the screen")
            diagnostics.onSceneChange()
            tracker.clear()
            observationCache.clear()
            overlayManager.clearTranslations()
            scanScheduler.requestFullScan()
            changeDetector.requestFullFrame()
        }

        val nowForScan = System.currentTimeMillis()
        val eligibleRegions = if (currentSettings.gameMode) {
            regionCooldown.eligible(regions, nowForScan).sortedBy { it.area }
        } else {
            regions
        }
        val plan = if (ocrBusy.get()) {
            // A pass is still running: do not advance the scheduler, just reuse the last result.
            ScanPlan(runOcr = false, fullScreen = false)
        } else {
            scanScheduler.decide(nowForScan, eligibleRegions.size)
        }
        // If a previous pass is still running (slow device, busy game) skip this one instead of
        // queueing another: overlapping ML Kit calls were the main source of memory pressure and
        // of the app dying when a game started.
        val runOcr = plan.runOcr && ocrBusy.compareAndSet(false, true)
        var scanResult: OcrScanResult? = null
        if (runOcr) {
            val ocrStarted = System.currentTimeMillis()
            val scannedRegions = if (plan.fullScreen) emptyList() else RegionMerger.merge(eligibleRegions, maxGapPx = 16)
            val recognized = try {
                val raw = if (plan.fullScreen) {
                    diagnostics.onFullScan()
                    ocrEngine.recognize(bitmap, null)
                } else {
                    diagnostics.onRegionScan()
                    ocrEngine.recognizeRegions(bitmap, scannedRegions)
                }
                validateOcrBlocks(raw)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                Logx.w("ocr failed: ${error.message}")
                diagnostics.onError(error.message ?: "ocr failed")
                scanResult = OcrScanResult.Failure(
                    mode = if (plan.fullScreen) OcrScanResult.Mode.FULL else OcrScanResult.Mode.PARTIAL,
                    reason = error.message ?: error.javaClass.simpleName,
                )
                scanScheduler.requestFullScan()
                emptyList()
            } finally {
                ocrBusy.set(false)
            }
            val ocrMs = System.currentTimeMillis() - ocrStarted
            diagnostics.onOcrTime(ocrMs)
            loadGovernor.report(ocrMs, tracker.snapshot().count { !it.hasTranslation })
            if (recognized.isNotEmpty()) {
                diagnostics.onTextsDetected(recognized.size)
                diagnostics.onOcrPreview(recognized.first().text)
            }
            if (currentSettings.gameMode && plan.runOcr && !plan.fullScreen && scannedRegions.isNotEmpty()) {
                regionCooldown.report(scannedRegions, recognized, System.currentTimeMillis())
            }
            if (scanResult == null) {
                scanResult = if (plan.fullScreen) {
                    OcrScanResult.FullSuccess(recognized)
                } else {
                    OcrScanResult.PartialSuccess(scannedRegions, recognized)
                }
            }
            if (plan.fullScreen && scanResult is OcrScanResult.FullSuccess) {
                regionCooldown.clear()
            }
        }

        val observations = scanResult?.let(observationCache::apply) ?: observationCache.snapshot()
        val visibleTracks = tracker.snapshot().filter {
            it.isTranslationUpToDate && !it.translatedText.isNullOrBlank()
        }
        val selfCapture = SelfCaptureFilter.filter(
            blocks = observations,
            displayedLabels = displayedLabels(currentSettings),
            mapping = screenMapping(),
            sourceTexts = visibleTracks.associate { it.id to it.sourceText },
        )
        if (selfCapture.excludedCount > 0) {
            diagnostics.onSelfCaptureFiltered(selfCapture.excludedCount)
            diagnostics.log("OCR self-capture excluded=${selfCapture.excludedCount} confirmedBy=renderedText+screenRect")
        }

        val grouped = ParagraphMerger.merge(selfCapture.blocks, gameMode = currentSettings.gameMode)
        val prioritized = grouped
            .sortedWith(
                compareByDescending<OcrTextBlock> { it.confidence ?: 0.5f }
                    .thenByDescending { it.box.area },
            )
            .take(MAX_TRACKED_BLOCKS)
        val resolved = resolveLanguages(prioritized, currentSettings)
        val now = System.currentTimeMillis()
        val confirmedOcr = scanResult is OcrScanResult.FullSuccess ||
            scanResult is OcrScanResult.PartialSuccess
        val trackIdsBeforeUpdate = tracker.snapshot().mapTo(HashSet()) { it.id }
        val update = tracker.update(
            resolved,
            now,
            advanceStability = confirmedOcr,
            protectedTrackIds = selfCapture.protectedTrackIds,
        )
        diagnostics.onTrackPipeline(
            created = update.active.count { it.id !in trackIdsBeforeUpdate },
            stable = update.translatable.size,
        )
        if (update.staleTranslationsDropped > 0) {
            diagnostics.onStaleDropped(update.staleTranslationsDropped)
        }
        diagnostics.onPendingTracks(update.translatable.size)

        renderOverlay(currentSettings)

        // Until the model is ready every request would fail; the tracks stay pending and are
        // dispatched on the first frame after warm-up completes.
        if (!modelsReady) return

        for (track in update.translatable) {
            diagnostics.log("pipeline stage=translation-ready track=${track.id} revision=${track.revision}")
            requestTranslation(track, settings.value)
        }
    }

    /**
     * Assigns a source language to every block and drops blocks that are already in the target
     * language (an Arabic UI, or our own overlay text reflected back by the capture).
     */
    private fun applyModeSwitch(currentSettings: TranslatorSettings) {
        val gameMode = currentSettings.gameMode
        if (gameModeActive == gameMode) return
        gameModeActive = gameMode
        changeDetector.setGameMode(gameMode)
        loadGovernor.setGameMode(gameMode)
        scanScheduler.updateInterval(if (gameMode) GAME_MODE_SCAN_INTERVAL_MS else ScanScheduler.DEFAULT_FULL_SCAN_INTERVAL_MS)
        scanScheduler.requestFullScan()
    }

    private fun screenMapping(): ScreenMapping {
        val (screenWidth, screenHeight) = overlayManager.screenSize()
        return ScreenMapping(lastFrameWidth, lastFrameHeight, screenWidth, screenHeight)
    }

    private fun displayedLabels(currentSettings: TranslatorSettings): List<com.mkkh01.livegametranslator.overlay.PlacedLabel> {
        if (!currentSettings.showOverlay || !overlayManager.isTranslationVisible() || !overlayManager.isAttached()) {
            return emptyList()
        }
        if (lastFrameWidth <= 0 || lastFrameHeight <= 0) return emptyList()
        val visible = tracker.snapshot().filter { it.isTranslationUpToDate && !it.translatedText.isNullOrBlank() }
        if (visible.isEmpty()) return emptyList()
        return OverlayPositionMapper.place(
            labels = visible.map { LabelRequest(it.id, it.translatedText.orEmpty(), it.box) },
            mapping = screenMapping(),
            config = OverlayLayoutConfig(positionMode = currentSettings.positionMode),
        )
    }

    private suspend fun resolveLanguages(
        blocks: List<OcrTextBlock>,
        currentSettings: TranslatorSettings,
    ): List<OcrTextBlock> {
        if (blocks.isEmpty()) return blocks
        val source = currentSettings.sourceLanguage
        val target = currentSettings.targetLanguage
        val resolved = ArrayList<OcrTextBlock>(blocks.size)
        for (block in blocks) {
            val language = if (source != Languages.AUTO) {
                source
            } else {
                val cacheKey = TextNormalizer.compact(block.text).ifEmpty { block.text }
                languageCache[cacheKey] ?: run {
                    val detected = try {
                        languageDetector.detect(block.text)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Exception) {
                        diagnostics.log("source language detection failed: ${error.javaClass.simpleName}")
                        null
                    } ?: Languages.guessFromScript(block.text)
                    if (languageCache.size > MAX_LANGUAGE_CACHE) languageCache.clear()
                    languageCache[cacheKey] = detected
                    detected
                }
            }
            if (sameLanguage(language, target)) {
                diagnostics.onTargetLanguageRejected()
                diagnostics.log("OCR stage=language-rejected len=${block.text.length} hash=${block.text.hashCode()}")
                continue
            }
            resolved.add(block.copy(detectedLanguage = language))
        }
        return resolved
    }

    private fun validateOcrBlocks(blocks: List<OcrTextBlock>): List<OcrTextBlock> {
        var confidenceRejected = 0
        var languageRejected = 0
        val accepted = ArrayList<OcrTextBlock>(blocks.size)
        for (block in blocks) {
            val reason = TextNormalizer.translationRejectionReason(
                raw = block.text,
                confidence = block.confidence,
                minLetters = 2,
            )
            if (reason == null) {
                accepted.add(block.copy(text = TextNormalizer.sanitizeForTranslation(block.text)))
            } else {
                if (reason == "confidence") confidenceRejected++ else languageRejected++
                diagnostics.log(
                    "OCR stage=rejected reason=$reason len=${block.text.length} hash=${block.text.hashCode()} conf=${block.confidence}",
                )
            }
        }
        diagnostics.onOcrValidation(
            raw = blocks.size,
            rejectedConfidence = confidenceRejected,
            rejectedLanguage = languageRejected,
            accepted = accepted.size,
        )
        diagnostics.log(
            "OCR stage=validation raw=${blocks.size} confidenceRejected=$confidenceRejected " +
                "filterRejected=$languageRejected accepted=${accepted.size}",
        )
        return accepted
    }

    private fun sameLanguage(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        return a.substringBefore('-').equals(b.substringBefore('-'), ignoreCase = true)
    }

    private fun stableTranslationKey(
        sourceLanguage: String,
        targetLanguage: String,
        text: String,
    ): String {
        val compact = TextNormalizer.compact(text).ifEmpty { TextNormalizer.normalize(text) }
        return "$sourceLanguage|$targetLanguage|$compact"
    }

    private fun requestTranslation(track: TrackedRegion, currentSettings: TranslatorSettings) {
        val sourceLanguage = track.language ?: currentSettings.sourceLanguage
        if (sourceLanguage == Languages.AUTO) {
            SystemLog.w(SystemLog.TAG_TRANSLATE, "skipped: source language unresolved len=${track.sourceText.length}")
            diagnostics.onTranslationFailure("SOURCE_LANGUAGE_UNRESOLVED", track.sourceText.length.toLong(), track.sourceText.hashCode())
            return
        }
        val stableKey = stableTranslationKey(sourceLanguage, currentSettings.targetLanguage, track.sourceText)
        val reused = synchronized(stableTranslations) { stableTranslations[stableKey] }
        if (reused != null) {
            diagnostics.log("translation stage=cache-hit track=${track.id} revision=${track.revision}")
            tracker.markRequested(track.id, track.revision)
            if (tracker.applyTranslation(
                    track.id,
                    track.revision,
                    reused,
                    expectedSceneGeneration = track.sceneGeneration,
                ) == ApplyOutcome.APPLIED
            ) {
                diagnostics.onTranslationApplied()
                renderOverlay(currentSettings, force = true)
            }
            return
        }
        tracker.markRequested(track.id, track.revision)
        diagnostics.onTranslationRequested()
        diagnostics.log(
            "translation stage=requested track=${track.id} revision=${track.revision} source=$sourceLanguage target=${currentSettings.targetLanguage}",
        )
        translationJobsInFlight.incrementAndGet()
        val translationJob = translationScope.launch(Dispatchers.IO) {
            val semaphore = if (currentSettings.gameMode) gameModeSemaphore else translationSemaphore
            semaphore.withPermit {
                val startedAt = System.currentTimeMillis()
                try {
                    val context = tracker.snapshot()
                        .filter { it.id != track.id && it.hasTranslation }
                        .map { it.sourceText }
                        .take(3)
                    val result = translationRepository.translate(
                        TranslationRequest(
                            text = track.sourceText,
                            sourceLanguage = sourceLanguage,
                            targetLanguage = currentSettings.targetLanguage,
                            context = context,
                            identity = TranslationRequestIdentity(
                                sessionId = sessionId,
                                sceneGeneration = track.sceneGeneration,
                                groupId = track.id,
                                sourceText = track.sourceText,
                                revision = track.revision,
                            ),
                        ),
                    )
                    SystemLog.i(
                        SystemLog.TAG_TRANSLATE,
                        "ok engine=${result.engineId} len=${track.sourceText.length} hash=${track.sourceText.hashCode()} in ${System.currentTimeMillis() - startedAt} ms",
                    )
                    synchronized(stableTranslations) {
                        if (stableTranslations.size >= MAX_LANGUAGE_CACHE) stableTranslations.clear()
                        stableTranslations[stableKey] = result.text
                    }
                    when (
                        tracker.applyTranslation(
                            track.id,
                            track.revision,
                            result.text,
                            expectedSceneGeneration = track.sceneGeneration,
                        )
                    ) {
                        ApplyOutcome.APPLIED -> {
                            diagnostics.onTranslationApplied()
                            renderOverlay(settings.value, force = true)
                        }

                        ApplyOutcome.STALE -> {
                            diagnostics.onStaleDropped()
                            SystemLog.i(SystemLog.TAG_TRANSLATE, "result dropped: STALE revision=${track.revision}")
                        }

                        ApplyOutcome.UNKNOWN -> {
                            diagnostics.onStaleDropped()
                            SystemLog.i(SystemLog.TAG_TRANSLATE, "result dropped: UNKNOWN track id=${track.id}")
                        }
                    }
                } catch (cancellation: CancellationException) {
                    // Stopping the session cancels in-flight translations: that is not an error and
                    // must not be reported to the user ("StandaloneCoroutine was cancelled").
                    throw cancellation
                } catch (error: Throwable) {
                    val reason = error.message ?: error.javaClass.simpleName
                    SystemLog.e(
                        SystemLog.TAG_TRANSLATE,
                        "FAILED len=${track.sourceText.length} hash=${track.sourceText.hashCode()} rev=${track.revision} cause=${fullCauseChain(error)}",
                        error,
                    )
                    diagnostics.onTranslationFailure(reason, track.sourceText.length.toLong(), track.sourceText.hashCode())
                    tracker.failTranslation(track.id, track.revision, System.currentTimeMillis())
                    onUserFacingError(getErrorMessage(error))
                }
            }
        }
        translationJob.invokeOnCompletion { translationJobsInFlight.decrementAndGet() }
    }

    /**
     * Renders the overlay ONLY when the visible translation set actually changes: a new label
     * appeared, a label was removed, its text changed, or its box moved. Frames where nothing
     * changed are counted and skipped - the Arabic labels are never re-displayed every second.
     */
    private fun renderOverlay(currentSettings: TranslatorSettings, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastRenderAtMs < MIN_RENDER_INTERVAL_MS) return
        val visible = tracker.snapshot().filter { it.hasTranslation && it.isTranslationUpToDate }
        if (!force) {
            val signature = OverlaySignature.signature(
                visible.map { OverlaySignature.VisibleLabel(it.id, it.box, it.translatedText.orEmpty()) }
            )
            if (signature == lastRenderSignature) {
                diagnostics.onRenderSkipped()
                lastRenderAtMs = now
                return
            }
            lastRenderSignature = signature
        }
        lastRenderAtMs = now
        if (visible.isEmpty()) {
            diagnostics.onBoxesPlaced(0)
            overlayManager.render(emptyList(), currentSettings)
            return
        }
        if (lastFrameWidth <= 0 || lastFrameHeight <= 0) {
            diagnostics.onBoxesPlaced(0)
            return
        }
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
        diagnostics.onBoxesPlaced(placed.size)
        overlayManager.render(placed, currentSettings)
    }

    private fun getErrorMessage(error: Throwable): String = when (error) {
        is TranslationException -> error.message ?: error.code
        else -> error.message ?: "TRANSLATION_FAILED"
    }

    /** Full cause chain: ML Kit wraps native errors, and the innermost message is the useful one. */
    private fun fullCauseChain(error: Throwable): String {
        val parts = mutableListOf<String>()
        var current: Throwable? = error
        while (current != null && parts.size < 6) {
            parts.add(current.javaClass.simpleName + ": " + (current.message ?: ""))
            current = current.cause
        }
        return parts.joinToString(" | ")
    }

    private fun recycle(bitmap: Bitmap) {
        if (!bitmap.isRecycled) bitmap.recycle()
    }

    @Synchronized
    private fun startNewSceneScope(sceneChange: Boolean = false) {
        if (sceneChange) diagnostics.onSceneTranslationsCancelled(translationJobsInFlight.get())
        sceneJob.cancel()
        sceneJob = SupervisorJob(sessionJob)
        translationScope = CoroutineScope(sceneJob + Dispatchers.Default)
    }

    companion object {
        const val MAX_CONCURRENT_TRANSLATIONS = 3
        private const val GAME_MODE_SCAN_INTERVAL_MS = 2_000L
        private const val MAX_TRACKED_BLOCKS = 16
        private const val MAX_LANGUAGE_CACHE = 400
        private const val MIN_RENDER_INTERVAL_MS = 50L
        const val WARM_UP_SENTENCE = "Hello"
    }
}
