package com.mkkh01.livegametranslator.presentation.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mkkh01.livegametranslator.app.AppContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SelfTestUiState(
    val running: Boolean = false,
    val success: Boolean? = null,
    val detail: String? = null,
)

class DiagnosticsViewModel(private val container: AppContainer) : ViewModel() {

    val snapshot = container.diagnostics.snapshot
    val events: StateFlow<List<String>> = container.diagnostics.events

    private val _selfTest = MutableStateFlow(SelfTestUiState())
    val selfTest: StateFlow<SelfTestUiState> = _selfTest.asStateFlow()

    fun clearEvents() = container.diagnostics.clearEvents()

    fun copyFullLogs() = container.copyFullLogs()

    fun copyBugReport() = container.copyBugReport()

    fun resetCounters() = container.diagnostics.resetCounters()

    /** Proves whether the translation engine works, independently of capture/OCR/overlay. */
    fun runTranslationSelfTest() {
        if (_selfTest.value.running) return
        _selfTest.value = SelfTestUiState(running = true)
        viewModelScope.launch {
            val result = container.runTranslationSelfTest()
            _selfTest.value = if (result.success) {
                SelfTestUiState(
                    running = false,
                    success = true,
                    detail = "${result.engineId}: ${result.translatedText}",
                )
            } else {
                SelfTestUiState(
                    running = false,
                    success = false,
                    detail = "${result.errorCode}: ${result.errorMessage.orEmpty()}",
                )
            }
        }
    }
}
