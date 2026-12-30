package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.translation.TranslationEngine
import com.mkkh01.livegametranslator.translation.TranslationException
import com.mkkh01.livegametranslator.translation.TranslationRepository
import com.mkkh01.livegametranslator.translation.TranslationRequest
import com.mkkh01.livegametranslator.translation.TranslationResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TranslationRepositoryTest {

    private class FakeEngine(
        private val answer: (String) -> String = { "مترجم:$it" },
        private val failWith: Throwable? = null,
    ) : TranslationEngine {
        override val id = "fake"
        override val requiresNetwork = false
        val calls = AtomicInteger(0)

        override suspend fun prepare(sourceLanguage: String, targetLanguage: String) = Unit

        override suspend fun translate(request: TranslationRequest): TranslationResult {
            calls.incrementAndGet()
            failWith?.let { throw it }
            return TranslationResult(answer(request.text), id)
        }
    }

    @Test
    fun `concurrent identical requests hit the engine once`() = runTest {
        val engine = FakeEngine()
        val repository = TranslationRepository(engineProvider = { engine }, scope = this)

        val results = (1..5).map {
            async { repository.translate(TranslationRequest("Hello there", "en", "ar")) }
        }.awaitAll()

        assertEquals(1, engine.calls.get())
        assertTrue(results.all { it.text == "مترجم:Hello there" })
    }

    @Test
    fun `second call is served from the cache`() = runTest {
        val engine = FakeEngine()
        val repository = TranslationRepository(engineProvider = { engine }, scope = this)

        repository.translate(TranslationRequest("Hello there", "en", "ar"))
        val second = repository.translate(TranslationRequest("Hello there", "en", "ar"))

        assertEquals(1, engine.calls.get())
        assertTrue(second.fromCache)
    }

    @Test
    fun `different target languages call the engine separately`() = runTest {
        val engine = FakeEngine()
        val repository = TranslationRepository(engineProvider = { engine }, scope = this)

        repository.translate(TranslationRequest("Hello there", "en", "ar"))
        repository.translate(TranslationRequest("Hello there", "en", "fr"))

        assertEquals(2, engine.calls.get())
    }

    @Test
    fun `engine failure is propagated and not cached`() = runTest {
        val engine = FakeEngine(failWith = TranslationException("NETWORK"))
        val repository = TranslationRepository(engineProvider = { engine }, scope = this)

        var failed = false
        runCatching { repository.translate(TranslationRequest("Hello", "en", "ar")) }
            .onFailure { failed = true }

        assertTrue(failed)
        assertEquals(0, repository.cacheStats().size)
    }

    @Test
    fun `a retry after a failure reaches the engine again`() = runTest {
        val engine = FakeEngine()
        val repository = TranslationRepository(engineProvider = { engine }, scope = this)

        repository.translate(TranslationRequest("Hello there", "en", "ar"))
        repository.clearCache()
        repository.translate(TranslationRequest("Hello there", "en", "ar"))

        assertEquals(2, engine.calls.get())
    }

    @Test
    fun `shared engine work continues while another consumer remains`() = runTest {
        val started = CompletableDeferred<Unit>()
        val engine = object : TranslationEngine {
            override val id = "slow"
            override val requiresNetwork = false
            val cancelled = AtomicInteger()

            override suspend fun prepare(sourceLanguage: String, targetLanguage: String) = Unit

            override suspend fun translate(request: TranslationRequest): TranslationResult {
                started.complete(Unit)
                try {
                    delay(Long.MAX_VALUE)
                } finally {
                    cancelled.incrementAndGet()
                }
                return TranslationResult("translated", id)
            }
        }
        val repository = TranslationRepository(engineProvider = { engine }, scope = this)
        val request = TranslationRequest("Hello", "en", "ar")
        val first = async { repository.translate(request) }
        val second = async { repository.translate(request) }
        runCurrent()
        started.await()
        runCurrent()

        first.cancelAndJoin()
        runCurrent()
        assertEquals(0, engine.cancelled.get())

        second.cancelAndJoin()
        runCurrent()
        assertEquals(1, engine.cancelled.get())
    }
}
