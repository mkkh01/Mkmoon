package com.mkkh01.livegametranslator.ocr

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrLine
import com.mkkh01.livegametranslator.core.model.OcrTextBlock

/**
 * Groups OCR lines that belong to the same paragraph into one block before translation.
 *
 * Why: OCR returns one block per *line*. Translating line by line destroys the sentence — the
 * Arabic comes out as fragments in the wrong order and the overlay flickers as each line is
 * translated separately. Merging neighbouring lines first gives the translator a whole sentence
 * (much better Arabic) and cuts the number of requests by ~4x (which also removes the stutter
 * while a game is running).
 *
 * A line joins the current paragraph when it is directly below it (gap smaller than a line height),
 * overlaps it horizontally and the paragraph is not already too long.
 *
 * Pure Kotlin, unit tested.
 */
object ParagraphMerger {

    const val DEFAULT_MAX_LINES = 4
    const val DEFAULT_MAX_CHARS = 320

    fun merge(
        blocks: List<OcrTextBlock>,
        maxLines: Int = DEFAULT_MAX_LINES,
        maxChars: Int = DEFAULT_MAX_CHARS,
    ): List<OcrTextBlock> {
        if (blocks.size <= 1) return blocks
        val sorted = blocks.sortedWith(compareBy({ it.box.top }, { it.box.left }))
        val paragraphs = ArrayList<OcrTextBlock>()
        var currentLines = ArrayList<OcrTextBlock>()
        var currentText = StringBuilder()
        var currentBox: Box? = null

        fun flush() {
            if (currentLines.isEmpty()) return
            val box = currentBox ?: currentLines.first().box
            paragraphs.add(
                OcrTextBlock(
                    text = currentText.toString().trim(),
                    box = box,
                    lines = currentLines.flatMap { line ->
                        line.lines.ifEmpty { listOf(OcrLine(text = line.text, box = line.box)) }
                    },
                    detectedLanguage = currentLines.first().detectedLanguage,
                ),
            )
            currentLines = ArrayList()
            currentText = StringBuilder()
            currentBox = null
        }

        for (block in sorted) {
            if (currentLines.isEmpty()) {
                currentLines.add(block)
                currentText.append(block.text)
                currentBox = block.box
                continue
            }
            if (currentLines.size >= maxLines ||
                currentText.length + block.text.length > maxChars ||
                !belongsToSameParagraph(currentLines.last(), currentBox, block)
            ) {
                flush()
                currentLines.add(block)
                currentText.append(block.text)
                currentBox = block.box
                continue
            }
            currentLines.add(block)
            if (currentText.isNotEmpty()) {
                // "exam-" + "ple" -> "example"; everything else gets a normal space.
                if (currentText.last() == '-') {
                    currentText.setLength(currentText.length - 1)
                } else {
                    currentText.append(' ')
                }
            }
            currentText.append(block.text)
            currentBox = union(currentBox, block.box)
        }
        flush()
        return paragraphs.filter { it.text.isNotBlank() }
    }

    private fun belongsToSameParagraph(previous: OcrTextBlock, union: Box?, next: OcrTextBlock): Boolean {
        val box = union ?: previous.box
        val lineHeight = maxOf(previous.box.height, 1)
        val verticalGap = next.box.top - box.bottom
        if (verticalGap > (lineHeight * 1.6f).toInt()) return false
        // The next line must not start above the current paragraph (multicolumn layouts).
        if (next.box.top < box.top - lineHeight) return false
        val overlap = horizontalOverlapRatio(box, next.box)
        return overlap >= 0.35f
    }

    private fun horizontalOverlapRatio(a: Box, b: Box): Float {
        val overlapLeft = maxOf(a.left, b.left)
        val overlapRight = minOf(a.right, b.right)
        val overlap = (overlapRight - overlapLeft).coerceAtLeast(0)
        val smallest = minOf(a.width, b.width).coerceAtLeast(1)
        return overlap.toFloat() / smallest.toFloat()
    }

    private fun union(a: Box?, b: Box): Box {
        if (a == null) return b
        return Box(
            left = minOf(a.left, b.left),
            top = minOf(a.top, b.top),
            right = maxOf(a.right, b.right),
            bottom = maxOf(a.bottom, b.bottom),
        )
    }
}
