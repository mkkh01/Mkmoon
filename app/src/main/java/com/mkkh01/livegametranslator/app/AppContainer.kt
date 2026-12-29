package com.mkkh01.livegametranslator.app

import android.content.Context
import android.content.Intent
import com.mkkh01.livegametranslator.MainActivity
import com.mkkh01.livegametranslator.capture.ScreenCaptureController
import com.mkkh01.livegametranslator.core.model.SessionStatus
import com.mkkh01.livegametranslator.data.DiagnosticsRepository
import com.mkkh01.livegametranslator.data.SettingsDataStore
import com.mkkh01.livegametranslator.data.TranslatorSettings
import com.mkkh01.livegametranslator.ocr.MlKitOcrEngine
import com.mkkh01.livegametranslator.ocr.OcrEngine
import com.mkkh01.livegametranslator.overlay.TranslationOverlayManager
import com.mkkh01.livegametranslator.pipeline.TranslationPipeline
import com.mkkh01.livegametranslator.translation.MlKitSourceLanguageDetector
import com.mkkh01.livegametranslator.translation.SourceLanguageDetector
import com.mkkh01.livegametranslator.translation.TranslationEngineFactory
import com.mkkh01.livegametranslator.translation.TranslationRepository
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

    val settingsDataStore = SettingsDataStore(context)
    val diagnostics = DiagnosticsRepository()
    val overlayManager = TranslationOverlayManager(context)
    val captureController = ScreenCaptureController(context)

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
    )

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

    suspend fun prepareTranslationModel() {
        val current = settingsState.value
        translationRepository.prepare(current.sourceLanguage, current.targetLanguage)
    }

    fun openApp(settings: Boolean = false) {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, settings)
        context.startActivity(intent)
    }
}
