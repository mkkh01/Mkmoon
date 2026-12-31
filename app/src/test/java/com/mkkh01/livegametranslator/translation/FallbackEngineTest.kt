package com.mkkh01.livegametranslator.translation

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeEngine(
    override val id: String,
    private val fail: Boolean,
    private val result: String,
    private val onPrepare: () -> Unit = {},
) : TranslationEngine {
    override val requiresNetwork: Boolean = fail
    override suspend fun prepare(sourceLanguage: String, targetLanguage: String) = onPrepare()
    override suspend fun translate(request: TranslationRequest): TranslationResult {
        if (fail) throw TranslationException("NETWORK_FAILED", "no network")
        return TranslationResult(text = result, engineId = id)
    }
}

class FallbackEngineTest {

    @Test
    fun `the primary engine is used when it works`() = runTest {
        val engine = FallbackTranslationEngine(FakeEngine("google", false, "مرحبا"), FakeEngine("mlkit", false, "أهلا"))
        val result = engine.translate(TranslationRequest("Hello", "en", "ar"))
        assertEquals("مرحبا", result.text)
        assertFalse(result.degraded)
    }

    @Test
    fun `the offline engine is used when the online one fails`() = runTest {
        val engine = FallbackTranslationEngine(FakeEngine("google", true, ""), FakeEngine("mlkit", false, "أهلا"))
        val result = engine.translate(TranslationRequest("Hello", "en", "ar"))
        assertEquals("أهلا", result.text)
        assertTrue(result.degraded)
    }

    @Test
    fun `resilient engine tries the next online service before offline ML Kit`() = runTest {
        val engine = ResilientFallbackEngine(
            listOf(
                FakeEngine("google", true, ""),
                FakeEngine("mymemory", false, "مرحبا"),
                FakeEngine("mlkit", false, "أهلا"),
            ),
        )
        val result = engine.translate(TranslationRequest("Hello", "en", "ar"))
        assertEquals("مرحبا", result.text)
        assertTrue(result.degraded)
        assertEquals("mymemory", result.engineId)
    }

    @Test
    fun `preparing online fallback does not download the offline model`() = runTest {
        var primaryPrepared = false
        var offlinePrepared = false
        val engine = ResilientFallbackEngine(
            listOf(
                FakeEngine("google", false, "مرحبا") { primaryPrepared = true },
                FakeEngine("mlkit", false, "أهلا") { offlinePrepared = true },
            ),
        )

        engine.prepare("en", "ar")

        assertTrue(primaryPrepared)
        assertFalse(offlinePrepared)
    }
}
