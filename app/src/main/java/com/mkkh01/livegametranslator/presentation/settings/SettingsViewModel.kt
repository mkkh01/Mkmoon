package com.mkkh01.livegametranslator.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mkkh01.livegametranslator.app.AppContainer
import com.mkkh01.livegametranslator.data.OverlayPositionMode
import com.mkkh01.livegametranslator.data.TranslationEngineType
import com.mkkh01.livegametranslator.data.TranslatorSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class ModelPreparationState { IDLE, WORKING, READY, FAILED }

class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    val settings = container.settingsState

    private val _modelState = MutableStateFlow(ModelPreparationState.IDLE)
    val modelState: StateFlow<ModelPreparationState> = _modelState.asStateFlow()

    fun setSourceLanguage(code: String) = update { it.copy(sourceLanguage = code) }

    fun setTargetLanguage(code: String) = update { it.copy(targetLanguage = code) }

    fun setTextSize(sp: Float) = update {
        it.copy(textSizeSp = sp.coerceIn(TranslatorSettings.MIN_TEXT_SIZE, TranslatorSettings.MAX_TEXT_SIZE))
    }

    fun setTextColor(argb: Int) = update { it.copy(textColorArgb = argb) }

    fun setBackgroundAlpha(alpha: Float) = update { it.copy(backgroundAlpha = alpha.coerceIn(0f, 1f)) }

    fun setPositionMode(mode: OverlayPositionMode) = update { it.copy(positionMode = mode) }

    fun setCoverOriginal(enabled: Boolean) = update { it.copy(coverOriginal = enabled) }

    fun setAnalysisFps(fps: Int) = update {
        it.copy(analysisFps = fps.coerceIn(TranslatorSettings.MIN_FPS, TranslatorSettings.MAX_FPS))
    }

    fun setCaptureScale(scale: Int) = update { it.copy(captureScale = scale.coerceIn(1, 3)) }

    fun setGameMode(enabled: Boolean) = update { it.copy(gameMode = enabled) }

    fun setBatterySaver(enabled: Boolean) = update { it.copy(batterySaver = enabled) }

    fun setEngine(engine: TranslationEngineType) = update { it.copy(engine = engine) }

    fun setRemoteUrl(url: String) = update { it.copy(remoteUrl = url.trim()) }

    fun setRemoteApiKey(key: String) = update { it.copy(remoteApiKey = key.trim()) }

    fun setDiagnosticsLogging(enabled: Boolean) = update { it.copy(diagnosticsLogging = enabled) }

    fun prepareModel() {
        if (_modelState.value == ModelPreparationState.WORKING) return
        viewModelScope.launch {
            _modelState.value = ModelPreparationState.WORKING
            _modelState.value = runCatching { container.prepareTranslationModel() }
                .fold(
                    onSuccess = { ModelPreparationState.READY },
                    onFailure = { ModelPreparationState.FAILED },
                )
        }
    }

    fun clearLocalData() {
        viewModelScope.launch { container.clearLocalData() }
    }

    private fun update(transform: (TranslatorSettings) -> TranslatorSettings) {
        viewModelScope.launch { container.updateSettingsNow(transform) }
    }
}
