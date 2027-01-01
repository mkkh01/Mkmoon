package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import com.mkkh01.livegametranslator.ocr.ParagraphMerger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end stability tests covering:
 * 1. Static book page across 30 consecutive OCR passes (box count, grouping, positions, translations).
 * 2. Continuously changing game dialogue (immediate detection and re-translation).
 * 3. Partial / incomplete OCR results (full paragraphs preserved).
 */
class BookAndGameStabilityTest {

    private fun bookPageLines(pass: Int): List<OcrTextBlock> {
        val jitterX = (pass % 3) - 1
        val jitterY = (pass % 2)
        val punct1 = if (pass % 2 == 0) "." else "…"
        val punct2 = if (pass % 3 == 0) "," else ""
        return listOf(
            // Paragraph 1 (6 lines)
            OcrTextBlock("The history of electrical engineering begins with", Box(40 + jitterX, 100 + jitterY, 900, 130 + jitterY), confidence = 0.92f),
            OcrTextBlock("early experiments in magnetism and static electricity", Box(40 + jitterX, 134 + jitterY, 900, 164 + jitterY), confidence = 0.90f),
            OcrTextBlock("that gradually transformed modern industry$punct2 and", Box(40 + jitterX, 168 + jitterY, 900, 198 + jitterY), confidence = 0.89f),
            OcrTextBlock("made long distance communication possible across", Box(40 + jitterX, 202 + jitterY, 900, 232 + jitterY), confidence = 0.91f),
            OcrTextBlock("continents and oceans during the nineteenth", Box(40 + jitterX, 236 + jitterY, 900, 266 + jitterY), confidence = 0.88f),
            OcrTextBlock("century$punct1", Box(40 + jitterX, 270 + jitterY, 220, 300 + jitterY), confidence = 0.87f),
            // Paragraph 2 (5 lines, separated by a blank line)
            OcrTextBlock("Later pioneers developed alternating current systems", Box(90 + jitterX, 360 + jitterY, 900, 390 + jitterY), confidence = 0.91f),
            OcrTextBlock("capable of delivering power efficiently over", Box(40 + jitterX, 394 + jitterY, 900, 424 + jitterY), confidence = 0.90f),
            OcrTextBlock("hundreds of miles to factories and homes", Box(40 + jitterX, 428 + jitterY, 900, 458 + jitterY), confidence = 0.89f),
            OcrTextBlock("without excessive losses in transmission", Box(40 + jitterX, 462 + jitterY, 900, 492 + jitterY), confidence = 0.92f),
            OcrTextBlock("lines$punct1", Box(40 + jitterX, 496 + jitterY, 180, 526 + jitterY), confidence = 0.86f),
        )
    }

    @Test
    fun `static book page remains stable across 30 consecutive OCR passes`() {
        val cache = ObservationCache()
        val tracker = TextRegionTracker()
        var translationRequests = 0
        var firstIds: List<Long>? = null
        var firstBoxes: List<Box>? = null

        for (pass in 1..30) {
            val rawLines = bookPageLines(pass)
            // Simulate occasional transient partial OCR on pass 10 and 20
            val scanResult = when (pass) {
                10 -> OcrScanResult.FullSuccess(rawLines.take(3))
                20 -> OcrScanResult.PartialSuccess(
                    regions = listOf(Box(40, 100, 400, 180)),
                    blocks = listOf(rawLines.first().copy(text = "The history")),
                )
                else -> OcrScanResult.FullSuccess(rawLines)
            }

            val cached = cache.apply(scanResult)
            val grouped = ParagraphMerger.merge(cached)
            assertEquals("Pass $pass should always have 2 merged paragraphs", 2, grouped.size)

            val update = tracker.update(grouped, nowMs = pass * 900L, advanceStability = true)
            assertEquals("Pass $pass should keep 2 active tracks", 2, update.active.size)

            if (firstIds == null) {
                firstIds = update.active.map { it.id }
                firstBoxes = update.active.map { it.box }
            } else {
                assertEquals("Pass $pass track IDs must not change", firstIds, update.active.map { it.id })
                assertEquals("Pass $pass boxes must remain stable", firstBoxes, update.active.map { it.box })
            }

            for (track in update.translatable) {
                translationRequests++
                tracker.markRequested(track.id, track.revision)
                tracker.applyTranslation(track.id, track.revision, "ترجمة الفقرة ${track.id}")
            }

            if (pass >= 2) {
                assertTrue(
                    "Pass $pass should keep translations up to date",
                    update.active.all { it.isTranslationUpToDate || tracker.track(it.id)?.isTranslationUpToDate == true },
                )
            }
        }

        assertEquals("Each of the 2 paragraphs should be translated exactly once across 30 passes", 2, translationRequests)
    }

    @Test
    fun `changing game dialogue is detected and translated without keeping old translation`() {
        val tracker = TextRegionTracker()
        val dialogueBox = Box(100, 800, 900, 920)

        // Dialogue 1 appears and stabilizes
        tracker.update(listOf(OcrTextBlock("Press START to begin the quest!", dialogueBox)), nowMs = 1_000)
        val stable1 = tracker.update(listOf(OcrTextBlock("Press START to begin the quest!", dialogueBox)), nowMs = 1_200)
        val t1 = stable1.translatable.single()
        tracker.markRequested(t1.id, t1.revision)
        tracker.applyTranslation(t1.id, t1.revision, "اضغط ابدأ لبدء المهمة!")
        assertEquals("اضغط ابدأ لبدء المهمة!", tracker.track(t1.id)?.translatedText)

        // Dialogue 2 replaces Dialogue 1 immediately in game
        val changed = tracker.update(listOf(OcrTextBlock("Beware of the dragon ahead.", dialogueBox)), nowMs = 1_500)
        assertEquals(0, changed.changedTexts)
        assertEquals("Old translation is kept while the candidate is confirmed", "اضغط ابدأ لبدء المهمة!", changed.active.single().translatedText)
        assertTrue(changed.active.single().isTranslationUpToDate)

        // Second observation confirms Dialogue 2 for translation
        val stable2 = tracker.update(listOf(OcrTextBlock("Beware of the dragon ahead.", dialogueBox)), nowMs = 1_700)
        assertEquals(1, stable2.changedTexts)
        assertNull("Old translation must be cleared after confirmation", stable2.active.single().translatedText)
        assertFalse(stable2.active.single().isTranslationUpToDate)
        assertEquals(1, stable2.translatable.size)
        val t2 = stable2.translatable.single()
        tracker.markRequested(t2.id, t2.revision)
        tracker.applyTranslation(t2.id, t2.revision, "احذر من التنين أمامك.")
        assertEquals("احذر من التنين أمامك.", tracker.track(t2.id)?.translatedText)
    }

    @Test
    fun `partial OCR result does not replace a full translated paragraph`() {
        val cache = ObservationCache()
        val tracker = TextRegionTracker()
        val box = Box(40, 100, 900, 260)
        val fullText = "This is a complete paragraph explaining the rules of the game in detail."

        cache.apply(OcrScanResult.FullSuccess(listOf(OcrTextBlock(fullText, box))))
        tracker.update(ParagraphMerger.merge(cache.snapshot()), nowMs = 1_000)
        val stable = tracker.update(ParagraphMerger.merge(cache.snapshot()), nowMs = 1_200)
        val track = stable.translatable.single()
        tracker.markRequested(track.id, track.revision)
        tracker.applyTranslation(track.id, track.revision, "هذه فقرة كاملة تشرح قواعد اللعبة بالتفصيل.")

        // Partial OCR returns only the first few words
        val partialBlocks = cache.apply(
            OcrScanResult.PartialSuccess(
                regions = listOf(Box(40, 100, 320, 140)),
                blocks = listOf(OcrTextBlock("This is a complete", Box(40, 100, 320, 140))),
            ),
        )
        val after = tracker.update(ParagraphMerger.merge(partialBlocks), nowMs = 1_600)
        assertEquals(1, after.active.size)
        assertEquals(fullText, after.active.single().sourceText)
        assertTrue(after.active.single().isTranslationUpToDate)
        assertTrue(after.translatable.isEmpty())
    }
}
