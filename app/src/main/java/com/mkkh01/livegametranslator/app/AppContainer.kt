package com.mkkh01.livegametranslator.app

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.mkkh01.livegametranslator.MainActivity
import com.mkkh01.livegametranslator.capture.ScreenCaptureController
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

    fun openApp(settings: Boolean = false) {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, settings)
        context.startActivity(intent)
    }
}
