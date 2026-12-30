package com.mkkh01.livegametranslator.translation

/** Engine-agnostic request. Only extracted text leaves the device, never screenshots. */
data class TranslationRequest(
    val text: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val context: List<String> = emptyList(),
    val identity: TranslationRequestIdentity? = null,
)

data class TranslationRequestIdentity(
    val sessionId: String,
    val sceneGeneration: Long,
    val groupId: Long,
    val sourceText: String,
    val revision: Long,
)

data class TranslationResult(
    val text: String,
    val engineId: String,
    val fromCache: Boolean = false,
    /** True when the preferred engine failed and a lower-quality fallback produced this text. */
    val degraded: Boolean = false,
)

/** Pluggable translation backend. */
interface TranslationEngine {
    /** Stable identifier, part of the cache key. */
    val id: String
    /** True when text leaves the device. */
    val requiresNetwork: Boolean
    /** Prepares the engine (e.g. downloads an offline model). */
    suspend fun prepare(sourceLanguage: String, targetLanguage: String)
    suspend fun translate(request: TranslationRequest): TranslationResult
    fun close() = Unit
}

class TranslationException(
    val code: String,
    message: String = code,
    cause: Throwable? = null,
) : Exception(message, cause)
