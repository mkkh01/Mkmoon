package com.mkkh01.livegametranslator.ocr

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParagraphMergerTest {

    private fun line(text: String, top: Int, left: Int = 40, right: Int = 900) =
        OcrTextBlock(text = text, box = Box(left, top, right, top + 30))

    @Test
    fun `consecutive lines become one paragraph`() {
        val merged = ParagraphMerger.merge(
            listOf(
                line("The speed of a DC series motor is", 100),
                line("controlled by varying the field current", 134),
                line("and the armature voltage.", 168),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals(
            "The speed of a DC series motor is controlled by varying the field current and the armature voltage.",
            merged.first().text,
        )
        assertEquals(100, merged.first().box.top)
        assertEquals(198, merged.first().box.bottom)
    }

    @Test
    fun `lines far apart are separate paragraphs`() {
        val merged = ParagraphMerger.merge(
            listOf(line("First paragraph here", 100), line("Second paragraph here", 400)),
        )
        assertEquals(2, merged.size)
    }

    @Test
    fun `lines from different columns are not merged`() {
        val merged = ParagraphMerger.merge(
            listOf(
                line("Left column text", 100, left = 20, right = 400),
                line("Right column", 104, left = 600, right = 1000),
            ),
        )
        assertEquals(2, merged.size)
    }

    @Test
    fun `a paragraph is capped so it never becomes a whole page`() {
        val lines = (0 until 10).map { line("Line $it of the page", 100 + it * 34) }
        val merged = ParagraphMerger.merge(lines, maxLines = 4)
        assertEquals(3, merged.size)
        assertTrue(merged.first().text.contains("Line 0"))
    }

    @Test
    fun `hyphenated line break is joined without a space`() {
        val merged = ParagraphMerger.merge(
            listOf(line("This is an exam-", 100), line("ple of a break.", 134)),
        )
        assertEquals("This is an example of a break.", merged.first().text)
    }

    @Test
    fun `long book paragraph up to 12 lines merges into a single box`() {
        val lines = (0 until 12).map { idx ->
            line("This is line number $idx of a long book paragraph", 100 + idx * 34)
        }
        val merged = ParagraphMerger.merge(lines)
        assertEquals(1, merged.size)
        assertEquals(12, merged.first().lines.size)
    }

    @Test
    fun `centered heading is not merged with body paragraph`() {
        val heading = OcrTextBlock(
            text = "Chapter One",
            box = Box(340, 100, 600, 146),
        )
        val body1 = line("The morning sun rose slowly over the quiet valley.", 156, left = 40, right = 900)
        val body2 = line("Birds began to sing across the tall pine trees.", 190, left = 40, right = 900)
        val merged = ParagraphMerger.merge(listOf(heading, body1, body2))
        assertEquals(2, merged.size)
        assertEquals("Chapter One", merged[0].text)
        assertTrue(merged[1].text.startsWith("The morning sun"))
    }

    @Test
    fun `indented new paragraph after completed sentence is kept separate`() {
        val p1Line1 = line("First paragraph starts here and continues across", 100, left = 40, right = 900)
        val p1Line2 = line("the full width of the page until it ends.", 134, left = 40, right = 620)
        val p2Line1 = line("Second paragraph begins with an indent here", 172, left = 95, right = 900)
        val p2Line2 = line("and continues along the normal left margin.", 206, left = 40, right = 900)

        val merged = ParagraphMerger.merge(listOf(p1Line1, p1Line2, p2Line1, p2Line2))
        assertEquals(2, merged.size)
        assertTrue(merged[0].text.endsWith("until it ends."))
        assertTrue(merged[1].text.startsWith("Second paragraph"))
    }

    @Test
    fun `interleaved two-column lines stay grouped per column`() {
        val l1 = line("Left column line one", 100, left = 20, right = 420)
        val r1 = line("Right column line one", 102, left = 520, right = 920)
        val l2 = line("Left column line two", 134, left = 20, right = 420)
        val r2 = line("Right column line two", 136, left = 520, right = 920)

        val merged = ParagraphMerger.merge(listOf(l1, r1, l2, r2))
        assertEquals(2, merged.size)
        assertEquals("Left column line one Left column line two", merged[0].text)
        assertEquals("Right column line one Right column line two", merged[1].text)
    }

    @Test
    fun `game mode keeps adjacent HUD and dialogue boxes separate`() {
        val merged = ParagraphMerger.merge(
            listOf(
                line("LV 5", 100, left = 20, right = 120),
                line("Elena", 100, left = 180, right = 300),
                line("The dragon is approaching.", 170, left = 180, right = 700),
            ),
            gameMode = true,
        )
        assertEquals(3, merged.size)
    }

    @Test
    fun `game mode merges only aligned adjacent dialogue lines`() {
        val merged = ParagraphMerger.merge(
            listOf(
                line("Open the eastern gate", 100, left = 100, right = 700),
                line("before the guards arrive", 134, left = 110, right = 710),
            ),
            gameMode = true,
        )
        assertEquals(1, merged.size)
        assertEquals("Open the eastern gate before the guards arrive", merged.first().text)
    }
}
