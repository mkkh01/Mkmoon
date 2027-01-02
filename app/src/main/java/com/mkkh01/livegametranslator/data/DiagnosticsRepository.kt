package com.mkkh01.livegametranslator.data

import com.mkkh01.livegametranslator.core.model.SessionStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Counters shown on the diagnostics screen. Contains no screen content by default. */
data class DiagnosticsSnapshot(
    val sessionStatus: SessionStatus = SessionStatus.IDLE,
    val lastFrameAtMs: Long? = null,
    val framesCaptured: Long = 0,
    val framesAnalyzed: Long = 0,
    val framesSkipped: Long = 0,
    val changedRegions: Long = 0,
    val textsDetected: Long = 0,
    val rawOcrResults: Long = 0,
    val ocrRejectedConfidence: Long = 0,
    val ocrRejectedLanguage: Long = 0,
    val ocrRejectedTargetLanguage: Long = 0,
    val ocrAccepted: Long = 0,
    val selfCaptureFiltered: Long = 0,
    val tracksCreated: Long = 0,
    val tracksStable: Long = 0,
    val overlayBoxesPlaced: Long = 0,
    val translationsCancelledByScene: Long = 0,
    val ocrAverageMs: Long = 0,
    val ocrSamples: Long = 0,
    val translationAverageMs: Long = 0,
    val translationSamples: Long = 0,
    val cacheHits: Long = 0,
    val cacheMisses: Long = 0,
    val staleResultsDropped: Long = 0,
    /** Frames where nothing on screen changed and the overlay was NOT re-rendered. */
    val rendersSkipped: Long = 0,
    val translationsApplied: Long = 0,
    val translationFailures: Long = 0,
    val translationsRequested: Long = 0,
    val pendingTranslationTracks: Long = 0,
    val lastTranslationError: String? = null,
    /** Length of the source text that failed last, if any (no content is kept). */
    val lastTranslationTextLength: Long? = null,
    /** Hash of the source text that failed last, if any (for correlation in logs). */
    val lastTranslationTextHash: Int? = null,
    /** How many whole-screen OCR passes ran (the pass that guarantees static pages are read). */
    val fullScans: Long = 0,
    /** Page turns / zooms / app switches detected (each one clears and re-translates the screen). */
    val sceneChanges: Long = 0,
    /** FULL (whole screen) or REGION (only the areas that changed) for the last OCR pass. */
    val lastScanMode: String? = null,
    /** True once the translation model is downloaded and warmed up for the active pair. */
    val modelsReady: Boolean = false,
    /** Average latency of the last translation measured after warm-up (ms). */
    val lastTranslationMs: Long = 0,
    /** Short preview of the last recognised text (RAM only, shown on demand in Diagnostics). */
    val lastOcrPreview: String? = null,
    /** Error of the CURRENT session; cleared as soon as a session runs successfully again. */
    val lastError: String? = null,
    /** Most recent error of any past session (history, never cleared). */
    val lastHistoricalError: String? = null,
    /** Current adaptive analysis interval chosen by the load governor (ms). */
    val pacingIntervalMs: Long = 0,
    /** Last recorded incident/crash line, if any (helps diagnose "it stops when I open a game"). */
    val lastIncident: String? = null,
)

/**
 * Thread-safe counters plus an optional bounded event log.
 * The event log stays disabled unless the user enables diagnostics logging in settings.
 */
class DiagnosticsRepository(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxEvents: Int = 80,
) {
    private val _snapshot = MutableStateFlow(DiagnosticsSnapshot())
    val snapshot: StateFlow<DiagnosticsSnapshot> = _snapshot.asStateFlow()

    private val _events = MutableStateFlow<List<String>>(emptyList())
    val events: StateFlow<List<String>> = _events.asStateFlow()

    @Volatile
    var loggingEnabled: Boolean = false

    fun setSessionStatus(status: SessionStatus, error: String? = null) {
        _snapshot.update { current ->
            when (status) {
                SessionStatus.RUNNING -> current.copy(
                    sessionStatus = status,
                    // A successful new session must not keep showing the previous session's error.
                    lastHistoricalError = current.lastError ?: current.lastHistoricalError,
                    lastError = null,
                )
                else -> current.copy(sessionStatus = status, lastError = error ?: current.lastError)
            }
        }
        if (error != null) log("error: $error")
    }

    fun onFrameCaptured(nowMs: Long = clock()) {
        _snapshot.update { it.copy(framesCaptured = it.framesCaptured + 1, lastFrameAtMs = nowMs) }
    }

    fun onFrameAnalyzed() {
        _snapshot.update { it.copy(framesAnalyzed = it.framesAnalyzed + 1) }
    }

    fun onFrameSkipped(count: Int = 1) {
        _snapshot.update { it.copy(framesSkipped = it.framesSkipped + count) }
    }

    fun onRegionsChanged(count: Int) {
        _snapshot.update { it.copy(changedRegions = it.changedRegions + count) }
    }

    fun onTextsDetected(count: Int) {
        _snapshot.update { it.copy(textsDetected = it.textsDetected + count) }
    }

    fun onOcrValidation(raw: Int, rejectedConfidence: Int, rejectedLanguage: Int, accepted: Int) {
        _snapshot.update {
            it.copy(
                rawOcrResults = it.rawOcrResults + raw,
                ocrRejectedConfidence = it.ocrRejectedConfidence + rejectedConfidence,
                ocrRejectedLanguage = it.ocrRejectedLanguage + rejectedLanguage,
                ocrAccepted = it.ocrAccepted + accepted,
            )
        }
    }

    fun onTargetLanguageRejected(count: Int = 1) {
        _snapshot.update { it.copy(ocrRejectedTargetLanguage = it.ocrRejectedTargetLanguage + count) }
    }

    fun onSelfCaptureFiltered(count: Int) {
        _snapshot.update { it.copy(selfCaptureFiltered = it.selfCaptureFiltered + count) }
    }

    fun onTrackPipeline(created: Int, stable: Int) {
        _snapshot.update {
            it.copy(
                tracksCreated = it.tracksCreated + created,
                tracksStable = it.tracksStable + stable,
            )
        }
    }

    fun onBoxesPlaced(count: Int) {
        _snapshot.update { it.copy(overlayBoxesPlaced = it.overlayBoxesPlaced + count) }
    }

    fun onSceneTranslationsCancelled(count: Int) {
        if (count <= 0) return
        _snapshot.update {
            it.copy(translationsCancelledByScene = it.translationsCancelledByScene + count)
        }
    }

    fun onOcrTime(ms: Long) {
        _snapshot.update {
            val samples = it.ocrSamples + 1
            val average = ((it.ocrAverageMs * it.ocrSamples) + ms) / samples
            it.copy(ocrSamples = samples, ocrAverageMs = average)
        }
    }

    fun onTranslationTime(ms: Long) {
        _snapshot.update {
            val samples = it.translationSamples + 1
            val average = ((it.translationAverageMs * it.translationSamples) + ms) / samples
            it.copy(
                translationSamples = samples,
                translationAverageMs = average,
                lastTranslationMs = ms,
            )
        }
    }

    fun onCacheHit() {
        _snapshot.update { it.copy(cacheHits = it.cacheHits + 1) }
    }

    fun onCacheMiss() {
        _snapshot.update { it.copy(cacheMisses = it.cacheMisses + 1) }
    }

    fun onStaleDropped(count: Int = 1) {
        _snapshot.update { it.copy(staleResultsDropped = it.staleResultsDropped + count) }
    }

    fun onSceneChange() {
        _snapshot.update { it.copy(sceneChanges = it.sceneChanges + 1) }
    }

    fun onPacing(intervalMs: Long) {
        if (intervalMs == _snapshot.value.pacingIntervalMs) return
        _snapshot.update { it.copy(pacingIntervalMs = intervalMs) }
    }

    fun onIncident(line: String) {
        _snapshot.update { it.copy(lastIncident = line) }
    }

    fun onFullScan() {
        _snapshot.update { it.copy(fullScans = it.fullScans + 1, lastScanMode = "FULL") }
    }

    fun onRegionScan() {
        _snapshot.update { it.copy(lastScanMode = "REGION") }
    }

    fun onModelsReady(ready: Boolean = true) {
        _snapshot.update { it.copy(modelsReady = ready) }
    }

    fun onTranslationRequested() {
        _snapshot.update { it.copy(translationsRequested = it.translationsRequested + 1) }
    }

    fun onPendingTracks(count: Int) {
        _snapshot.update { it.copy(pendingTranslationTracks = count.toLong()) }
    }

    fun onOcrPreview(text: String?) {
        val preview = text?.take(60)
        if (preview == _snapshot.value.lastOcrPreview) return
        _snapshot.update { it.copy(lastOcrPreview = preview) }
    }

    fun onRenderSkipped() {
        _snapshot.update { it.copy(rendersSkipped = it.rendersSkipped + 1) }
    }

    fun onTranslationApplied() {
        _snapshot.update { current ->
            if (current.lastError == current.lastTranslationError) {
                current.copy(
                    translationsApplied = current.translationsApplied + 1,
                    lastError = null,
                    lastHistoricalError = current.lastError ?: current.lastHistoricalError,
                )
            } else {
                current.copy(translationsApplied = current.translationsApplied + 1)
            }
        }
    }

    fun onTranslationFailure(
        reason: String,
        textLength: Long = 0,
        textHash: Int = 0,
    ) {
        _snapshot.update {
            it.copy(
                translationFailures = it.translationFailures + 1,
                lastError = reason,
                lastTranslationError = reason,
                lastTranslationTextLength = textLength,
                lastTranslationTextHash = textHash,
            )
        }
        log("translation failed: $reason (len=$textLength)")
    }

    fun onError(message: String) {
        _snapshot.update { it.copy(lastError = message) }
        log("error: $message")
    }

    /** No-op unless the user enabled diagnostics logging. */
    fun log(message: String) {
        if (!loggingEnabled) return
        val stamp = clock()
        _events.update { current ->
            val next = current + "[$stamp] $message"
            if (next.size > maxEvents) next.takeLast(maxEvents) else next
        }
    }

    fun clearEvents() {
        _events.value = emptyList()
    }

    fun resetCounters() {
        _snapshot.value = DiagnosticsSnapshot(sessionStatus = _snapshot.value.sessionStatus)
    }
}
