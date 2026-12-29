package com.mkkh01.livegametranslator.capture

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.mkkh01.livegametranslator.core.model.SessionError
import com.mkkh01.livegametranslator.core.model.SessionState
import com.mkkh01.livegametranslator.core.model.SessionStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single source of truth for the capture session state. It starts/stops the foreground service
 * and exposes the state to the UI. MediaProjection consent always comes from the system dialog.
 */
class ScreenCaptureController(private val context: Context) {

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    val isRunning: Boolean
        get() = _state.value.status == SessionStatus.RUNNING || _state.value.status == SessionStatus.PAUSED

    fun start(resultCode: Int, data: Intent) {
        _state.value = SessionState(status = SessionStatus.STARTING)
        val intent = ScreenCaptureService.startIntent(context, resultCode, data)
        ContextCompat.startForegroundService(context, intent)
    }

    fun stop() {
        sendToService(ScreenCaptureService.stopIntent(context))
        _state.value = SessionState(status = SessionStatus.IDLE)
    }

    fun pause() {
        sendToService(ScreenCaptureService.pauseIntent(context))
    }

    fun resume() {
        sendToService(ScreenCaptureService.resumeIntent(context))
    }

    /**
     * The service is already in the foreground, so a plain startService() is enough; the
     * fallback keeps notification actions safe if that ever changes.
     */
    private fun sendToService(intent: Intent) {
        runCatching { context.startService(intent) }
            .onFailure { ContextCompat.startForegroundService(context, intent) }
    }

    internal fun onServiceState(status: SessionStatus, message: String? = null, error: SessionError? = null) {
        _state.value = _state.value.copy(
            status = status,
            message = message,
            errorCode = error,
            startedAtMs = when (status) {
                SessionStatus.RUNNING -> _state.value.startedAtMs ?: System.currentTimeMillis()
                SessionStatus.IDLE -> null
                else -> _state.value.startedAtMs
            },
        )
    }

    internal fun onCaptureFailed(error: SessionError, message: String) {
        _state.value = SessionState(status = SessionStatus.ERROR, message = message, errorCode = error)
    }
}
