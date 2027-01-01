package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextRegionTrackerTest {

    private val dialogueBox = Box(100, 800, 900, 900)

    private fun block(text: String, box: Box = dialogueBox) = OcrTextBlock(text = text, box = box)

    @Test
    fun `a single observation is not translated until it is stable`() {
        val tracker = TextRegionTracker()
        val update = tracker.update(listOf(block("Where are you going?")), nowMs = 1_000)
        assertEquals(1, update.active.size)
        assertTrue(update.translatable.isEmpty())
    }

    @Test
    fun `stable text becomes translatable once`() {
        val tracker = TextRegionTracker()
        tracker.update(listOf(block("Where are you going?")), nowMs = 1_000)
        val second = tracker.update(listOf(block("Where are you going?")), nowMs = 1_200)

        assertEquals(1, second.translatable.size)
        val track = second.translatable.first()
        tracker.markRequested(track.id, track.revision)

        val third = tracker.update(listOf(block("Where are you going?")), nowMs = 1_400)
        assertTrue(third.translatable.isEmpty())
    }

    @Test
    fun `new dialogue increments revision and hides stale translation`() {
        val tracker = TextRegionTracker()
        tracker.update(listOf(block("Where are you going?")), nowMs = 1_000)
        val stable = tracker.update(listOf(block("Where are you going?")), nowMs = 1_200)
        val first = stable.translatable.first()
        tracker.markRequested(first.id, first.revision)
        assertEquals(ApplyOutcome.APPLIED, tracker.applyTranslation(first.id, first.revision, "إلى أين تذهب؟"))

        val changed = tracker.update(listOf(block("I am going home now")), nowMs = 2_000)
        val track = changed.active.first()
        // First observation is only a candidate: the current translation remains visible.
        assertEquals(1L, track.revision)
        assertEquals("إلى أين تذهب؟", track.translatedText)
        assertTrue(track.isTranslationUpToDate)

        val confirmed = tracker.update(listOf(block("I am going home now")), nowMs = 2_200)
        val confirmedTrack = confirmed.active.first()
        assertEquals(2L, confirmedTrack.revision)
        // A translation for the previous text must not remain visible under changed OCR.
        assertNull(confirmedTrack.translatedText)
        assertFalse(confirmedTrack.hasTranslation)
        assertFalse(confirmedTrack.isTranslationUpToDate)
        assertTrue(confirmed.translatable.isEmpty())
    }

    @Test
    fun `a translation that arrives after the text changed is dropped`() {
        val tracker = TextRegionTracker()
        tracker.update(listOf(block("Where are you going?")), nowMs = 1_000)
        val stable = tracker.update(listOf(block("Where are you going?")), nowMs = 1_200)
        val first = stable.translatable.first()
        tracker.markRequested(first.id, first.revision)

        tracker.update(listOf(block("I am going home now")), nowMs = 1_500)

        // Late result for revision 1 must never be applied to revision 2.
        assertEquals(ApplyOutcome.STALE, tracker.applyTranslation(first.id, first.revision, "إلى أين تذهب؟"))
        val current = tracker.snapshot().first()
        assertEquals(2L, current.revision)
        // Nothing was ever applied for revision 1 in this test, so there is nothing to keep.
        assertNull(current.translatedText)
    }

    @Test
    fun `short detection gaps keep the overlay alive`() {
        val tracker = TextRegionTracker()
        tracker.update(listOf(block("Where are you going?")), nowMs = 1_000)
        val stable = tracker.update(listOf(block("Where are you going?")), nowMs = 1_200)
        val track = stable.translatable.first()
        tracker.markRequested(track.id, track.revision)
        tracker.applyTranslation(track.id, track.revision, "إلى أين تذهب؟")

        val gap = tracker.update(emptyList(), nowMs = 1_500)
        assertEquals(1, gap.active.size)
        assertTrue(gap.removedIds.isEmpty())
    }

    @Test
    fun `disappeared text is removed after the grace period`() {
        val tracker = TextRegionTracker()
        tracker.update(listOf(block("Where are you going?")), nowMs = 1_000)
        val removed = tracker.update(emptyList(), nowMs = 3_000)

        assertTrue(removed.active.isEmpty())
        assertEquals(1, removed.removedIds.size)
    }

    @Test
    fun `ocr noise does not create a new revision`() {
        val tracker = TextRegionTracker()
        tracker.update(listOf(block("Loading the game world")), nowMs = 1_000)
        val second = tracker.update(listOf(block("Loading the game world.")), nowMs = 1_200)

        assertEquals(1L, second.active.first().revision)
        assertEquals(1, second.duplicatesSkipped)
    }

    @Test
    fun `two separate dialogue boxes are tracked independently`() {
        val tracker = TextRegionTracker()
        val npc = Box(100, 100, 800, 200)
        val player = Box(100, 900, 800, 1000)
        val update = tracker.update(
            listOf(block("Hello adventurer", npc), block("I need a sword", player)),
            nowMs = 1_000,
        )
        assertEquals(2, update.active.size)
    }

    @Test
    fun `very short texto are ignored`() {
        val tracker = TextRegionTracker()
        val update = tracker.update(listOf(block("12")), nowMs = 1_000)
        assertTrue(update.active.isEmpty())
    }

    @Test
    fun `failed translations are retried after the delay`() {
        val tracker = TextRegionTracker()
        tracker.update(listOf(block("Where are you going?")), nowMs = 1_000)
        val stable = tracker.update(listOf(block("Where are you going?")), nowMs = 1_200)
        val track = stable.translatable.first()
        tracker.markRequested(track.id, track.revision)
        tracker.failTranslation(track.id, track.revision, nowMs = 1_300)

        val soon = tracker.update(listOf(block("Where are you going?")), nowMs = 1_500)
        assertTrue(soon.translatable.isEmpty())

        val later = tracker.update(listOf(block("Where are you going?")), nowMs = 5_000)
        assertEquals(1, later.translatable.size)
    }

    @Test
    fun `apply translation on unknown track is reported`() {
        val tracker = TextRegionTracker()
        assertEquals(ApplyOutcome.UNKNOWN, tracker.applyTranslation(99, 1, "نص"))
        assertNotNull(tracker.snapshot())
    }

    @Test
    fun `a screen full of text is fully tracked instead of thrashing`() {
        // v1.0.3 kept only 10 tracks and evicted the oldest while iterating new blocks, so a
        // 40-line PDF page ended up with a single translation request. This is that regression.
        val tracker = TextRegionTracker()
        val blocks = (1..40).map { index ->
            block("Result line number $index of the report", Box(20, index * 40, 900, index * 40 + 30))
        }
        val first = tracker.update(blocks, nowMs = 1_000)
        assertEquals(40, first.active.size)
        val second = tracker.update(blocks, nowMs = 1_200)
        assertEquals(40, second.active.size)
        assertEquals(40, second.translatable.size)
    }

    @Test
    fun `a two letter ui label is worth translating`() {
        val tracker = TextRegionTracker()
        val update = tracker.update(listOf(block("OK")), nowMs = 1_000)
        assertEquals(1, update.active.size)
    }

    @Test
    fun `clearing a scene never reuses a track id or accepts its old generation`() {
        val tracker = TextRegionTracker()
        val oldTrack = tracker.update(listOf(block("Old page text")), nowMs = 1_000).active.single()
        tracker.clear()
        val newTrack = tracker.update(listOf(block("New page text")), nowMs = 2_000).active.single()

        assertTrue(newTrack.id != oldTrack.id)
        assertTrue(newTrack.sceneGeneration > oldTrack.sceneGeneration)
        assertEquals(
            ApplyOutcome.STALE,
            tracker.applyTranslation(
                newTrack.id,
                newTrack.revision,
                "stale translation",
                expectedSceneGeneration = oldTrack.sceneGeneration,
            ),
        )
        assertNull(tracker.track(newTrack.id)?.translatedText)
    }

    @Test
    fun `the same text read twice in the same spot is not translated twice`() {
        val tracker = TextRegionTracker()
        val original = block("Speed Control Method", Box(100, 800, 900, 860))
        tracker.update(listOf(original), nowMs = 1_000)
        val second = tracker.update(listOf(original), nowMs = 1_100)
        tracker.markRequested(second.translatable.first().id, second.translatable.first().revision)
        tracker.applyTranslation(second.translatable.first().id, second.translatable.first().revision, "طريقة التحكم")

        // A second OCR pass returns the same line with a slightly different box (region + full scan).
        val jittered = block("Speed  Control Method", Box(98, 802, 902, 862))
        val third = tracker.update(listOf(jittered), nowMs = 1_300)

        assertEquals(1, third.active.size)
        assertEquals(1, third.duplicatesSkipped)
    }

    @Test
    fun `ocr jitter does not move a region`() {
        // The user's report: boxes "change every second, sometimes lower, sometimes higher".
        val tracker = TextRegionTracker()
        val stable = Box(100, 800, 900, 860)
        tracker.update(listOf(block("Speed control method", stable)), nowMs = 1_000)
        tracker.update(listOf(block("Speed control method", stable)), nowMs = 1_200)
        repeat(5) { index ->
            val jittered = Box(100 + index % 3, 800 + (index % 4), 900 + index % 3, 860 + (index % 4))
            tracker.update(listOf(block("Speed control method", jittered)), nowMs = 1_400L + index * 200)
        }
        assertEquals(stable, tracker.snapshot().first().box)
    }

    @Test
    fun `a real move of the dialogue updates the region`() {
        val tracker = TextRegionTracker()
        tracker.update(listOf(block("Where are you going?")), nowMs = 1_000)
        tracker.update(listOf(block("Where are you going?")), nowMs = 1_200)
        val moved = Box(100, 400, 900, 460)
        tracker.update(listOf(block("Where are you going?", moved)), nowMs = 1_400)
        // A far move is a different region: the new box appears immediately (the old one is kept
        // for the anti-flicker grace period and then removed).
        assertTrue(tracker.snapshot().any { it.box == moved })
    }

    @Test
    fun `two independently confirmed OCR observations are required`() {
        val tracker = TextRegionTracker()
        val update = tracker.update(listOf(block("New page content")), nowMs = 1_000)
        assertTrue(update.translatable.isEmpty())
        val cached = tracker.update(listOf(block("New page content")), nowMs = 1_050, advanceStability = false)
        assertTrue(cached.translatable.isEmpty())
        val stable = tracker.update(listOf(block("New page content")), nowMs = 1_100)
        assertEquals(1, stable.translatable.size)
    }

    @Test
    fun `low confidence OCR is ignored`() {
        val tracker = TextRegionTracker()
        val noisy = OcrTextBlock("Qatie N Dgxy Lo Ame", dialogueBox, confidence = 0.2f)
        assertTrue(tracker.update(listOf(noisy), nowMs = 1_000).active.isEmpty())
    }

    @Test
    fun `zoomed text updates its box immediately`() {
        val tracker = TextRegionTracker()
        val small = Box(100, 800, 900, 840)
        tracker.update(listOf(block("Zoomed paragraph", small)), nowMs = 1_000)
        tracker.update(listOf(block("Zoomed paragraph", small)), nowMs = 1_200)
        val zoomed = Box(60, 780, 1000, 900)
        tracker.update(listOf(block("Zoomed paragraph", zoomed)), nowMs = 1_400)
        assertEquals(zoomed, tracker.snapshot().first().box)
    }

    @Test
    fun `one transient OCR character error keeps the existing translation`() {
        val tracker = TextRegionTracker()
        tracker.update(listOf(block("Welcome to the city")), nowMs = 1_000)
        val stable = tracker.update(listOf(block("Welcome to the city")), nowMs = 1_200)
        val track = stable.translatable.first()
        tracker.markRequested(track.id, track.revision)
        tracker.applyTranslation(track.id, track.revision, "مرحبا بك في المدينة")

        val bad = tracker.update(listOf(block("Welcome to the citv")), nowMs = 1_400)
        assertEquals(1L, bad.active.first().revision)
        assertEquals("مرحبا بك في المدينة", bad.active.first().translatedText)
        val recovered = tracker.update(listOf(block("Welcome to the city")), nowMs = 1_600)
        assertEquals(1L, recovered.active.first().revision)
        assertEquals("مرحبا بك في المدينة", recovered.active.first().translatedText)
        assertEquals(0, recovered.changedTexts)
    }

    @Test
    fun `repeated independent OCR text changes are confirmed`() {
        val tracker = TextRegionTracker()
        tracker.update(listOf(block("Press START")), nowMs = 1_000)
        tracker.update(listOf(block("Press START")), nowMs = 1_200)
        val firstChange = tracker.update(listOf(block("Choose a weapon")), nowMs = 1_400)
        assertEquals(1L, firstChange.active.first().revision)
        val confirmed = tracker.update(listOf(block("Choose a weapon")), nowMs = 1_600)
        assertEquals(2L, confirmed.active.first().revision)
        assertEquals(1, confirmed.changedTexts)
        assertEquals("Choose a weapon", confirmed.active.first().sourceText)
    }
}
