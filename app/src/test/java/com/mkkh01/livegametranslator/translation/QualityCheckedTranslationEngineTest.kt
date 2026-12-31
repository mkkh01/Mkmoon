package com.mkkh01.livegametranslator.translation

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class QualityCheckedTranslationEngineTest {

    @Test
    fun `rejects untranslated Latin output for Arabic target`() = runTest {
        val engine = QualityCheckedTranslationEngine(
            FakeQualityEngine("offline", "What's going on?"),
        )

        try {
            engine.translate(TranslationRequest("What's going on?", "en", "ar"))
            fail("Expected untranslated output to be rejected")
        } catch (error: TranslationException) {
            assertEquals("LOW_QUALITY_RESULT", error.code)
        }
    }

    @Test
    fun `accepts Arabic output for Arabic target`() = runTest {
        val engine = QualityCheckedTranslationEngine(
            FakeQualityEngine("online", "ماذا يحدث؟"),
        )

        assertEquals(
            "ماذا يحدث؟",
            engine.translate(TranslationRequest("What's going on?", "en", "ar")).text,
        )
    }

    private class FakeQualityEngine(
        override val id: String,
        private val result: String,
    ) : TranslationEngine {
        override val requiresNetwork: Boolean = false
        override suspend fun prepare(sourceLanguage: String, targetLanguage: String) = Unit
        override suspend fun translate(request: TranslationRequest) =
            TranslationResult(result, id)
    }
}
