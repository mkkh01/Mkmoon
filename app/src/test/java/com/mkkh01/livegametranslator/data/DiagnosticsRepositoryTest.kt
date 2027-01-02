package com.mkkh01.livegametranslator.data

import com.mkkh01.livegametranslator.core.model.SessionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiagnosticsRepositoryTest {

    @Test
    fun `a new running session clears the current error but keeps it as history`() {
        val repo = DiagnosticsRepository(clock = { 0 })
        repo.setSessionStatus(SessionStatus.ERROR, error = "boom")
        assertEquals("boom", repo.snapshot.value.lastError)
        assertNull(repo.snapshot.value.lastHistoricalError)

        repo.setSessionStatus(SessionStatus.RUNNING)
        assertNull("current error must be cleared by a successful session", repo.snapshot.value.lastError)
        assertEquals("boom", repo.snapshot.value.lastHistoricalError)
    }

    @Test
    fun `a new error replaces the current error and updates history`() {
        val repo = DiagnosticsRepository(clock = { 0 })
        repo.setSessionStatus(SessionStatus.ERROR, error = "first")
        repo.setSessionStatus(SessionStatus.RUNNING)
        repo.setSessionStatus(SessionStatus.ERROR, error = "second")

        assertEquals("second", repo.snapshot.value.lastError)
        assertEquals("first", repo.snapshot.value.lastHistoricalError)
    }

    @Test
    fun `translation failure is both current and historical after a recovery`() {
        val repo = DiagnosticsRepository(clock = { 0 })
        repo.onTranslationFailure("TRANSLATE_FAILED", 39, 12345)
        assertEquals("TRANSLATE_FAILED", repo.snapshot.value.lastError)
        assertEquals(39L, repo.snapshot.value.lastTranslationTextLength)
        assertEquals(12345, repo.snapshot.value.lastTranslationTextHash)

        repo.setSessionStatus(SessionStatus.RUNNING)
        assertNull(repo.snapshot.value.lastError)
        assertEquals("TRANSLATE_FAILED", repo.snapshot.value.lastHistoricalError)
    }

    @Test
    fun `idle does not silently erase a real error`() {
        val repo = DiagnosticsRepository(clock = { 0 })
        repo.setSessionStatus(SessionStatus.ERROR, error = "revoked")
        repo.setSessionStatus(SessionStatus.IDLE)
        assertEquals("revoked", repo.snapshot.value.lastError)
    }

    @Test
    fun `a successful translation clears only the current translation error`() {
        val repo = DiagnosticsRepository(clock = { 0 })
        repo.onTranslationFailure("ALL_ENGINES_FAILED", 4, 12)

        repo.onTranslationApplied()

        assertNull(repo.snapshot.value.lastError)
        assertEquals("ALL_ENGINES_FAILED", repo.snapshot.value.lastTranslationError)
        assertEquals(1L, repo.snapshot.value.translationsApplied)
    }

    @Test
    fun `ocr stages retain separate filter and overlay counters`() {
        val repo = DiagnosticsRepository(clock = { 0 })
        repo.onOcrValidation(raw = 4, rejectedConfidence = 1, rejectedLanguage = 1, accepted = 2)
        repo.onTargetLanguageRejected()
        repo.onSelfCaptureFiltered(1)
        repo.onTrackPipeline(created = 2, stable = 1)
        repo.onBoxesPlaced(1)

        assertEquals(4L, repo.snapshot.value.rawOcrResults)
        assertEquals(1L, repo.snapshot.value.ocrRejectedConfidence)
        assertEquals(1L, repo.snapshot.value.ocrRejectedLanguage)
        assertEquals(1L, repo.snapshot.value.ocrRejectedTargetLanguage)
        assertEquals(2L, repo.snapshot.value.ocrAccepted)
        assertEquals(1L, repo.snapshot.value.selfCaptureFiltered)
        assertEquals(2L, repo.snapshot.value.tracksCreated)
        assertEquals(1L, repo.snapshot.value.tracksStable)
        assertEquals(1L, repo.snapshot.value.overlayBoxesPlaced)
    }
}
