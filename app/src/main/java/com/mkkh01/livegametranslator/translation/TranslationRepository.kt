package com.mkkh01.livegametranslator.translation

import com.mkkh01.livegametranslator.data.DiagnosticsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Single entry point for translations: cache -> in-flight de-duplication -> engine.
 *
 * The same sentence requested twice concurrently results in exactly one engine call, and a
 * failed result is never cached.
 */
class TranslationRepository(
    private val engineProvider: suspend () -> TranslationEngine,
    private val cache: TranslationCache = TranslationCache(),
    private val diagnostics: DiagnosticsRepository? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val mutex = Mutex()
    private data class InFlight(
        val job: Deferred<Result<TranslationResult>>,
        var consumers: Int = 0,
    )

    private val inFlight = HashMap<String, InFlight>()

    suspend fun translate(request: TranslationRequest): TranslationResult {
        val engine = engineProvider()
        diagnostics?.log("translation stage=engine-selected id=${engine.id.take(48)}")
        val key = cache.key(request.text, request.sourceLanguage, request.targetLanguage, engine.id)

        val cached = cache.get(key)
        if (cached != null) {
            diagnostics?.onCacheHit()
            return TranslationResult(text = cached, engineId = engine.id, fromCache = true)
        }
        diagnostics?.onCacheMiss()

        val entry = mutex.withLock {
            val existing = inFlight[key]
            val selected = existing ?: InFlight(
                job = scope.async { runCatching { callEngine(engine, request) } },
            ).also { inFlight[key] = it }
            selected.consumers++
            selected
        }

        try {
            val outcome = entry.job.await()
            val result = outcome.getOrElse { error ->
                if (error is CancellationException) throw error
                throw error
            }
            cache.put(key, result.text)
            return result
        } finally {
            mutex.withLock {
                entry.consumers--
                if (entry.consumers == 0) {
                    if (inFlight[key] === entry) inFlight.remove(key)
                    if (!entry.job.isCompleted) entry.job.cancel()
                }
            }
        }
    }

    /** Warms up the engine (e.g. downloads the offline model) for the given pair. */
    suspend fun prepare(sourceLanguage: String, targetLanguage: String) {
        val engine = engineProvider()
        val source = if (sourceLanguage == Languages.AUTO) "en" else sourceLanguage
        engine.prepare(source, targetLanguage)
    }

    private suspend fun callEngine(
        engine: TranslationEngine,
        request: TranslationRequest,
    ): TranslationResult {
        val started = System.currentTimeMillis()
        return try {
            val result = engine.translate(request)
            diagnostics?.onTranslationTime(System.currentTimeMillis() - started)
            result
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            throw error
        }
    }

    fun clearCache() = cache.clear()

    fun cacheStats(): CacheStats = CacheStats(hits = cache.hits, misses = cache.misses, size = cache.size)

    data class CacheStats(val hits: Long, val misses: Long, val size: Int)
}
