package com.mkkh01.livegametranslator.core.model

enum class SessionStatus {
    IDLE,
    STARTING,
    RUNNING,
    PAUSED,
    ERROR,
}

data class SessionState(
    val status: SessionStatus = SessionStatus.IDLE,
    val message: String? = null,
    val startedAtMs: Long? = null,
    val errorCode: SessionError? = null,
)

enum class SessionError {
    OVERLAY_PERMISSION_MISSING,
    CAPTURE_PERMISSION_DENIED,
    PROJECTION_STOPPED_BY_SYSTEM,
    PROJECTION_REAUTH_REQUIRED,
    SERVICE_START_FAILED,
    OCR_FAILURE,
    UNKNOWN,
}
