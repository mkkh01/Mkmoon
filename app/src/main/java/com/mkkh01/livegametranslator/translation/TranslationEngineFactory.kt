package com.mkkh01.livegametranslator.translation

import com.mkkh01.livegametranslator.data.TranslationEngineType
import com.mkkh01.livegametranslator.data.TranslatorSettings
import kotlinx.coroutines.flow.StateFlow

/** Resolves the engine that matches the current settings without recreating clients per call. */
class TranslationEngineFactory(private val settings: StateFlow<TranslatorSettings>) {

    private val mlKit = MlKitTranslationEngine()
    private val onDevice = QualityCheckedTranslationEngine(mlKit)
    private val googleWeb = QualityCheckedTranslationEngine(GoogleWebTranslationEngine())
    private val myMemory = QualityCheckedTranslationEngine(MyMemoryTranslationEngine())
    private var qualityFirst: ResilientFallbackEngine? = null
    private var myMemoryFallback: FallbackTranslationEngine? = null
    private var remoteCache: Pair<String, TranslationEngine>? = null

    fun current(): TranslationEngine {
        val current = settings.value
        return when {
            current.engine == TranslationEngineType.GOOGLE_WEB ->
                qualityFirst ?: ResilientFallbackEngine(
                    listOf(googleWeb, myMemory, onDevice),
                ).also { qualityFirst = it }

            current.engine == TranslationEngineType.MYMEMORY ->
                myMemoryFallback ?: FallbackTranslationEngine(myMemory, onDevice).also {
                    myMemoryFallback = it
                }

            current.engine == TranslationEngineType.REMOTE && current.remoteUrl.isNotBlank() -> {
                val key = "${current.remoteUrl}|${current.remoteApiKey}"
                remoteCache?.takeIf { it.first == key }?.second ?: QualityCheckedTranslationEngine(
                    RemoteTranslationEngine(
                        baseUrl = current.remoteUrl,
                        apiKey = current.remoteApiKey,
                    ),
                ).also { remoteCache = key to it }
            }

            else -> onDevice
        }
    }

    fun onDeviceEngine(): MlKitTranslationEngine = mlKit

    /** True when the selected engine sends text off the device. */
    fun leavesDevice(): Boolean = current().requiresNetwork

    fun close() {
        mlKit.close()
        remoteCache = null
    }
}
