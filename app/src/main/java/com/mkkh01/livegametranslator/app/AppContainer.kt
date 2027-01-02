package com.mkkh01.livegametranslator.app

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.mkkh01.livegametranslator.MainActivity
import com.mkkh01.livegametranslator.capture.ScreenCaptureController
import com.mkkh01.livegametranslator.BuildConfig
import com.mkkh01.livegametranslator.core.model.SessionStatus
import com.mkkh01.livegametranslator.data.DiagnosticsRepository
import com.mkkh01.livegametranslator.data.SettingsDataStore
import com.mkkh01.livegametranslator.data.TranslatorSettings
import com.mkkh01.livegametranslator.ocr.MlKitOcrEngine
import com.mkkh01.livegametranslator.ocr.OcrEngine
import com.mkkh01.livegametranslator.overlay.TranslationOverlayManager
import com.mkkh01.livegametranslator.pipeline.LoadGovernor
import com.mkkh01.livegametranslator.pipeline.TranslationPipeline
import com.mkkh01.livegametranslator.translation.Languages
import com.mkkh01.livegametranslator.translation.MlKitSourceLanguageDetector
import com.mkkh01.livegametranslator.translation.SourceLanguageDetector
import com.mkkh01.livegametranslator.translation.TranslationEngineFactory
import com.mkkh01.livegametranslator.translation.TranslationException
import com.mkkh01.livegametranslator.translation.TranslationRepository
import com.mkkh01.livegametranslator.translation.TranslationRequest
import com.mkkh01.livegametranslator.util.IncidentLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Manual dependency container (no DI framework: fewer moving parts, faster builds).
 * One instance lives in [TranslatorApplication] and is shared by the UI and the service.
 */
class AppContainer(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastUserNoticeAtMs = 0L

    val settingsDataStore = SettingsDataStore(context)
    val diagnostics = DiagnosticsRepository()
    val overlayManager = TranslationOverlayManager(context)
    val captureController = ScreenCaptureController(context)

    /** Adaptive frame pacing shared by the service (producer) and the pipeline (consumer). */
    val loadGovernor = LoadGovernor()

    val settingsState: StateFlow<TranslatorSettings> = settingsDataStore.settings
        .stateIn(scope, SharingStarted.Eagerly, TranslatorSettings())

    private val engineFactory = TranslationEngineFactory(settingsState)
    val translationRepository = TranslationRepository(
        engineProvider = { engineFactory.current() },
        diagnostics = diagnostics,
    )
    val languageDetector: SourceLanguageDetector = MlKitSourceLanguageDetector()

    private val ocrEngine: OcrEngine by lazy { MlKitOcrEngine() }

    init {
        // A crash from the previous run is the most useful thing we can show after a restart.
        IncidentLog.lastIncident?.let { diagnostics.onIncident(it) }
        scope.launch {
            settingsState
                .map { it.diagnosticsLogging }
                .distinctUntilChanged()
                .collect { diagnostics.loggingEnabled = it }
        }
        overlayManager.callbacks = object : TranslationOverlayManager.Callbacks {
            override fun onTogglePause() {
                if (captureController.state.value.status == SessionStatus.PAUSED) {
                    captureController.resume()
                } else {
                    captureController.pause()
                }
            }

            override fun onToggleTranslationVisibility() {
                val visible = overlayManager.isTranslationVisible()
                scope.launch { updateSettings { it.copy(showOverlay = visible) } }
            }

            override fun onOpenSettings() {
                openApp(settings = true)
            }

            override fun onStopSession() {
                captureController.stop()
            }
        }
    }

    fun createPipeline(): TranslationPipeline = TranslationPipeline(
        ocrEngine = ocrEngine,
        translationRepository = translationRepository,
        languageDetector = languageDetector,
        overlayManager = overlayManager,
        diagnostics = diagnostics,
        settings = settingsState,
        scope = scope,
        onUserFacingError = ::notifyUser,
        loadGovernor = loadGovernor,
    )

    /**
     * Translation failures used to be visible only on the diagnostics screen. A throttled toast
     * makes the common cases obvious (missing offline model, no network, bad server URL).
     */
    private fun notifyUser(message: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastUserNoticeAtMs < USER_NOTICE_THROTTLE_MS) return
        lastUserNoticeAtMs = now
        mainHandler.post { runCatching { Toast.makeText(context, message, Toast.LENGTH_LONG).show() } }
    }

    fun updateSettings(transform: (TranslatorSettings) -> TranslatorSettings) =
        scope.launch { settingsDataStore.update(transform) }

    suspend fun updateSettingsNow(transform: (TranslatorSettings) -> TranslatorSettings) =
        settingsDataStore.update(transform)

    suspend fun clearLocalData() {
        settingsDataStore.clear()
        translationRepository.clearCache()
        diagnostics.clearEvents()
        diagnostics.resetCounters()
    }

    /**
     * Translates a fixed sentence through the currently selected engine.
     * Used by the diagnostics screen to prove whether the engine itself works, independently of
     * capture/OCR/overlay.
     */
    suspend fun runTranslationSelfTest(): TranslationSelfTestResult {
        val current = settingsState.value
        val source = if (current.sourceLanguage == Languages.AUTO) "en" else current.sourceLanguage
        return try {
            val compiled = translationRepository.translate(
                TranslationRequest(
                    text = TRANSLATION_SELF_TEST_SENTENCE,
                    sourceLanguage = source,
                    targetLanguage = current.targetLanguage,
                ),
            )
            TranslationSelfTestResult(
                success = true,
                engineId = compiled.engineId,
                translatedText = compiled.text,
                fromCache = compiled.fromCache,
            )
        } catch (error: Throwable) {
            TranslationSelfTestResult(
                success = false,
                engineId = engineFactory.current().id,
                errorCode = (error as? TranslationException)?.code ?: error::class.java.simpleName,
                errorMessage = error.message,
            )
        }
    }

    data class TranslationSelfTestResult(
        val success: Boolean,
        val engineId: String,
        val translatedText: String? = null,
        val fromCache: Boolean = false,
        val errorCode: String? = null,
        val errorMessage: String? = null,
    )

    suspend fun prepareTranslationModel() {
        val current = settingsState.value
        translationRepository.prepare(current.sourceLanguage, current.targetLanguage)
    }

    private companion object {
        const val USER_NOTICE_THROTTLE_MS = 12_000L
        const val TRANSLATION_SELF_TEST_SENTENCE = "Hello, how are you today?"
    }

    /**
     * Everything needed to diagnose a failure in one paste: session state, error code, counters,
     * incidents and the active settings. No screen content, no recognised text.
     */
    fun buildBugReport(): String {
        val session = captureController.state.value
        val diagnostics = diagnostics.snapshot.value
        val current = settingsState.value
        val incidents = runCatching { IncidentLog.tail(8) }.getOrDefault(emptyList())
        return buildString {
            appendLine("=== Live Game Translator — تقرير مشكلة ===")
            appendLine("app: ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
            appendLine("device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
            appendLine("session: ${session.status} code=${session.errorCode} message=${session.message}")
            appendLine("engine=${current.engine} src=${current.sourceLanguage} dst=${current.targetLanguage} gameMode=${current.gameMode}")
            appendLine("scan: ${current.effectiveCaptureScale} capture scale, ${current.effectiveAnalysisFps} fps")
            appendLine("frames captured=${diagnostics.framesCaptured} analyzed=${diagnostics.framesAnalyzed} skipped=${diagnostics.framesSkipped}")
            appendLine("ocr avg=${diagnostics.ocrAverageMs}ms fullScans=${diagnostics.fullScans} scans=${diagnostics.lastScanMode} scenes=${diagnostics.sceneChanges}")
            appendLine("ocr pipeline raw=${diagnostics.rawOcrResults} confidenceRejected=${diagnostics.ocrRejectedConfidence} filterRejected=${diagnostics.ocrRejectedLanguage} targetLanguage=${diagnostics.ocrRejectedTargetLanguage} accepted=${diagnostics.ocrAccepted} selfCapture=${diagnostics.selfCaptureFiltered}")
            appendLine("tracks created=${diagnostics.tracksCreated} stable=${diagnostics.tracksStable} overlayBoxes=${diagnostics.overlayBoxesPlaced} sceneCancelled=${diagnostics.translationsCancelledByScene}")
            appendLine("texts=${diagnostics.textsDetected} requests=${diagnostics.translationsRequested} applied=${diagnostics.translationsApplied} failed=${diagnostics.translationFailures} stale=${diagnostics.staleResultsDropped} rendersSkipped=${diagnostics.rendersSkipped}")
            appendLine("pacing=${diagnostics.pacingIntervalMs}ms modelsReady=${diagnostics.modelsReady}")
            appendLine("lastError=${diagnostics.lastError}")
            appendLine("lastTranslationError=${diagnostics.lastTranslationError} len=${diagnostics.lastTranslationTextLength} hash=${diagnostics.lastTranslationTextHash}")
            appendLine("lastOcrPreview=${diagnostics.lastOcrPreview}")
            appendLine("--- incidents ---")
            if (incidents.isEmpty()) appendLine("(none)") else incidents.forEach { appendLine(it) }
            appendLine("--- system log (last 150 lines) ---")
            com.mkkh01.livegametranslator.core.logging.SystemLog.tail(150).forEach { appendLine(it) }
            appendLine("--- full log file ---")
            appendLine(com.mkkh01.livegametranslator.core.logging.SystemLog.filePath(context) ?: "(in-memory only)")
        }
    }

    /** Copies the full in-memory system log (last 2000 lines) to the clipboard. */
    fun copyFullLogs() {
        val lines = com.mkkh01.livegametranslator.core.logging.SystemLog.all()
        val report = buildString {
            appendLine("=== Live Game Translator — السجلات الكاملة ===")
            appendLine("app: ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
            lines.forEach { appendLine(it) }
        }
        mainHandler.post {
            runCatching {
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("LGT logs", report))
            }
        }
        diagnostics.onIncident("تم نسخ السجلات الكاملة إلى الحافظة")
    }

    fun copyBugReport() {
        val report = buildBugReport()
        mainHandler.post {
            runCatching {
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("LGT report", report))
            }
        }
        diagnostics.onIncident("تم نسخ تقرير المشكلة إلى الحافظة")
    }

    fun openApp(settings: Boolean = false) {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, settings)
        context.startActivity(intent)
    }
}
