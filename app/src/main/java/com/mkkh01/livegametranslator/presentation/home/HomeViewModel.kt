package com.mkkh01.livegametranslator.presentation.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mkkh01.livegametranslator.app.AppContainer
import com.mkkh01.livegametranslator.data.TranslatorSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class HomeViewModel(private val container: AppContainer) : ViewModel() {

    val sessionState = container.captureController.state
    val settings: StateFlow<TranslatorSettings> = container.settingsState
    val diagnostics = container.diagnostics.snapshot

    private val _overlayPermissionGranted = MutableStateFlow(container.overlayManager.hasPermission())
    val overlayPermissionGranted: StateFlow<Boolean> = _overlayPermissionGranted.asStateFlow()

    fun refreshPermissionState() {
        _overlayPermissionGranted.value = container.overlayManager.hasPermission()
    }

    fun setSourceLanguage(code: String) = update { it.copy(sourceLanguage = code) }

    fun setTargetLanguage(code: String) = update { it.copy(targetLanguage = code) }

    fun setShowOverlay(enabled: Boolean) = update { it.copy(showOverlay = enabled) }

    fun stopSession() = container.captureController.stop()

    fun pauseSession() = container.captureController.pause()

    fun resumeSession() = container.captureController.resume()

    private fun update(transform: (TranslatorSettings) -> TranslatorSettings) {
        viewModelScope.launch { container.updateSettingsNow(transform) }
    }
}
