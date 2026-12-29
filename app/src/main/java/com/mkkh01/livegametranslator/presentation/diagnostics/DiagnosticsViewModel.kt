package com.mkkh01.livegametranslator.presentation.diagnostics

import androidx.lifecycle.ViewModel
import com.mkkh01.livegametranslator.app.AppContainer
import kotlinx.coroutines.flow.StateFlow

class DiagnosticsViewModel(private val container: AppContainer) : ViewModel() {

    val snapshot = container.diagnostics.snapshot
    val events: StateFlow<List<String>> = container.diagnostics.events

    fun clearEvents() = container.diagnostics.clearEvents()

    fun resetCounters() = container.diagnostics.resetCounters()
}
