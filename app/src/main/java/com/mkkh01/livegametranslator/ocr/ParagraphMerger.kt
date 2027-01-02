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

    const val DEFAULT_MAX_LINES = 15
    const val DEFAULT_MAX_CHARS = 800

    private class OpenParagraph(first: OcrTextBlock) {
        val lines = ArrayList<OcrTextBlock>().apply { add(first) }
        val text = StringBuilder(first.text)
        var box: Box = first.box
        var totalHeight: Int = first.box.height.coerceAtLeast(1)

        val avgLineHeight: Int
            get() = (totalHeight / lines.size.coerceAtLeast(1)).coerceAtLeast(1)

        /** Left margin of body lines (ignoring an indented first line if 2+ lines exist). */
        val bodyLeft: Int
            get() = if (lines.size >= 2) {
                lines.drop(1).minOf { it.box.left }
            } else {
                lines.first().box.left
            }

        fun append(block: OcrTextBlock) {
            lines.add(block)
            if (text.isNotEmpty()) {
                // "exam-" + "ple" -> "example"; everything else gets a normal space.
                if (text.last() == '-') {
                    text.setLength(text.length - 1)
                } else {
                    text.append(' ')
                }
            }
            text.append(block.text)
            box = union(box, block.box)
            totalHeight += block.box.height.coerceAtLeast(1)
        }

        fun toOcrTextBlock(): OcrTextBlock = OcrTextBlock(
            text = text.toString().trim(),
            box = box,
            lines = lines.flatMap { line ->
                line.lines.ifEmpty { listOf(OcrLine(text = line.text, box = line.box, confidence = line.confidence)) }
            },
            confidence = lines.mapNotNull { it.confidence }.takeIf { it.isNotEmpty() }?.average()?.toFloat(),
            detectedLanguage = lines.first().detectedLanguage,
        )
    }

    fun merge(
        blocks: List<OcrTextBlock>,
        maxLines: Int = DEFAULT_MAX_LINES,
        maxChars: Int = DEFAULT_MAX_CHARS,
        gameMode: Boolean = false,
    ): List<OcrTextBlock> {
        if (blocks.size <= 1) return blocks
        if (gameMode) {
            val separated = blocks.filter { it.text.isNotBlank() }.map { block ->
                val text = block.text.trim()
                val isHudCounter = text.length <= 12 &&
                    (text.matches(Regex("""(?i)^(hp|lv|xp|mp|ap|sp|cp)\s*[:.]?\s*\d.*$""")) ||
                        text.all { it.isDigit() || it in " ,./:×%" })
                if (isHudCounter) block else block
            }
            return separated
                .sortedWith(compareBy({ it.box.top }, { it.box.left }))
                .flatMap { block ->
                    val highLines = block.lines.filter { it.text.isNotBlank() }
                    if (highLines.size <= 1) listOf(block)
                    else mergeGameDialogLines(highLines, block)
                }
        }
        val sorted = blocks.sortedWith(compareBy({ it.box.top }, { it.box.left }))
        val openParagraphs = ArrayList<OpenParagraph>()
        val completed = ArrayList<OcrTextBlock>()

        for (block in sorted) {
            if (block.text.isBlank()) continue

            // Close paragraphs that are far above the current block to keep matching fast and local.
            val iterator = openParagraphs.iterator()
            while (iterator.hasNext()) {
                val para = iterator.next()
                val maxKeepGap = (para.avgLineHeight * 2.5f).toInt().coerceAtLeast(20)
                if (block.box.top - para.box.bottom > maxKeepGap) {
                    completed.add(para.toOcrTextBlock())
                    iterator.remove()
                }
            }

            var target: OpenParagraph? = null
            for (i in openParagraphs.indices.reversed()) {
                val candidate = openParagraphs[i]
                val extra = if (candidate.text.isNotEmpty() && candidate.text.last() != '-') 1 else 0
                if (candidate.lines.size < maxLines &&
                    candidate.text.length + extra + block.text.length <= maxChars &&
                    belongsToSameParagraph(candidate, block)
                ) {
                    target = candidate
                    break
                }
            }

            if (target != null) {
                target.append(block)
            } else {
                openParagraphs.add(OpenParagraph(block))
            }
        }

        for (para in openParagraphs) {
            completed.add(para.toOcrTextBlock())
        }

        return completed
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy({ it.box.top }, { it.box.left }))
    }

    private fun belongsToSameParagraph(para: OpenParagraph, next: OcrTextBlock): Boolean {
        val previous = para.lines.last()
        val box = para.box
        val lineHeight = maxOf(para.avgLineHeight, previous.box.height, 1)
        val nextHeight = maxOf(next.box.height, 1)

        val verticalGap = next.box.top - previous.box.bottom
        if (verticalGap > (lineHeight * 1.15f).toInt()) return false
        // The next line must not start above the previous line or above the paragraph.
        if (next.box.top < previous.box.top - (lineHeight * 0.5f).toInt()) return false
        if (next.box.top < box.top - lineHeight) return false

        // Different font sizes (e.g. heading vs body text) must stay separate.
        val heightRatio = maxOf(lineHeight, nextHeight).toFloat() / minOf(lineHeight, nextHeight).toFloat()
        if (heightRatio > 1.45f) return false

        val overlap = horizontalOverlapRatio(box, next.box)
        if (overlap < 0.35f) return false

        // A centered short heading/title above a wider body line must not merge with the paragraph.
        if (para.lines.size == 1 &&
            previous.box.width < next.box.width * 0.65f &&
            previous.box.left > next.box.left + (lineHeight * 1.5f).toInt() &&
            previous.box.right < next.box.right - (lineHeight * 1.5f).toInt() &&
            !endsWithContinuation(previous.text)
        ) {
            return false
        }

        // A right-side margin note or page number must not merge into a wider paragraph.
        if (next.box.left > box.left + (box.width * 0.5f).toInt() &&
            next.box.width < box.width * 0.4f &&
            (endsSentence(previous.text) || next.text.trim().length <= 6)
        ) {
            return false
        }

        // First-line indentation of a new paragraph after a completed sentence or short last line.
        if (para.lines.size >= 2 &&
            next.box.left > para.bodyLeft + (lineHeight * 0.8f).toInt() &&
            (endsSentence(previous.text) || previous.box.right < box.right - lineHeight * 2)
        ) {
            return false
        }

        // Short last line ending a sentence followed by a noticeable gap indicates a paragraph break.
        if (endsSentence(previous.text)) {
            val shortLastLine = previous.box.right < box.right - (box.width * 0.22f).toInt()
            if (shortLastLine && verticalGap > (lineHeight * 0.45f).toInt()) return false
            if (verticalGap > (lineHeight * 0.75f).toInt()) return false
        }

        return true
    }

    private fun endsSentence(text: String): Boolean {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return false
        val last = trimmed.last()
        if (last in setOf('.', '!', '?', '…', '؟', '؛', ':')) return true
        if (trimmed.length >= 2 && last in setOf('"', '”', '’', '\'', ')', ']', '»')) {
            return trimmed[trimmed.length - 2] in setOf('.', '!', '?', '…', '؟')
        }
        return false
    }

    private fun endsWithContinuation(text: String): Boolean {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return false
        return trimmed.last() in setOf('-', ',', ';', '،')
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

    private fun mergeGameDialogLines(
        lines: List<OcrLine>,
        fallback: OcrTextBlock,
    ): List<OcrTextBlock> {
        val sorted = lines.sortedWith(compareBy({ it.box.top }, { it.box.left }))
        val result = ArrayList<OcrTextBlock>()
        var currentLines = ArrayList<OcrLine>()
        var currentBox: Box? = null
        var currentText = StringBuilder()

        fun flush() {
            if (currentLines.isEmpty()) return
            val box = currentBox ?: return
            result.add(
                OcrTextBlock(
                    text = currentText.toString().trim(),
                    box = box,
                    lines = currentLines.toList(),
                    confidence = currentLines.mapNotNull { it.confidence }.takeIf { it.isNotEmpty() }
                        ?.average()?.toFloat(),
                    detectedLanguage = fallback.detectedLanguage,
                ),
            )
            currentLines = ArrayList()
            currentBox = null
            currentText = StringBuilder()
        }

        for (line in sorted) {
            val previous = currentLines.lastOrNull()
            val lineHeight = maxOf(line.box.height, previous?.box?.height ?: line.box.height, 1)
            val gap = if (previous == null) 0 else line.box.top - previous.box.bottom
            val existingBox = currentBox
            val overlap = existingBox?.let { horizontalOverlapRatio(it, line.box) } ?: 0f
            val heightRatio = if (previous == null) 1f else
                maxOf(previous.box.height, line.box.height).toFloat() /
                    minOf(previous.box.height, line.box.height).coerceAtLeast(1).toFloat()
            val canJoin = previous != null &&
                currentLines.size < 4 &&
                currentText.length + line.text.length <= 300 &&
                gap in 0..(lineHeight * 0.9f).toInt() &&
                overlap >= 0.55f &&
                heightRatio <= 1.35f

            if (previous == null || canJoin) {
                if (currentLines.isNotEmpty() && currentText.isNotEmpty()) currentText.append(' ')
                currentText.append(line.text)
                currentLines.add(line)
                currentBox = if (currentBox == null) line.box else union(currentBox, line.box)
            } else {
                flush()
                currentText.append(line.text)
                currentLines.add(line)
                currentBox = line.box
            }
        }
        flush()
        return result.ifEmpty { listOf(fallback) }
    }
}
