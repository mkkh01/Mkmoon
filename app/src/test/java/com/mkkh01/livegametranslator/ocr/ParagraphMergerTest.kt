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
}
