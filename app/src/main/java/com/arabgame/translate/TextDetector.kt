package com.arabgame.translate

/**
 * صف واحد اكتشفه OCR مع إحداثياته على الشاشة.
 */
data class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val heightPx: Int get() = bottom - top
    val widthPx: Int get() = right - left
    val key: String get() = text.lowercase().replace(Regex("\\s+"), " ").trim()
}

/**
 * مجموعة خطوط متجاورة في نفس المنطقة (مثلاً مربع حوار كامل).
 */
data class OverlayBlock(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val lines: List<OcrLine>
) {
    val heightPx: Int get() = bottom - top
    val widthPx: Int get() = right - left
    val key: String get() = text.lowercase().replace(Regex("\\s+"), " ").trim()

    fun contains(line: OcrLine): Boolean =
        left <= line.left && line.left <= right &&
        top <= line.top && line.top <= bottom
}

/**
 * استخراج النصوص من نتيجه OCR (ML Kit) وتجميع الخطوات المتجاورة في كتل.
 */
object TextDetector {

    fun detect(visionText: com.google.mlkit.vision.text.Text?): List<OcrLine> {
        val out = ArrayList<OcrLine>()
        if (visionText == null) return out
        try {
            val blocks = visionText.getTextBlocks() ?: return out
            for (block in blocks) {
                val lines = block.getLines() ?: continue
                for (line in lines) {
                    val box = line.getBoundingBox() ?: continue
                    val text = line.getText()?.trim() ?: continue
                    if (text.length < 2) continue
                    // تجاهل الخطوط القصيرة جداً / نقاط في الأصوات
                    if (box.width() < 0 || box.height() < 0) continue
                    // منع الخطوط الواضحة بالكامل (مثل الصور بلا نص)
                    val letterCount = text.count { it.isLetterOrDigit() }
                    if (letterCount < 2) continue
                    out.add(
                        OcrLine(
                            text = text,
                            left = box.left,
                            top = box.top,
                            right = box.right,
                            bottom = box.bottom
                        )
                    )
                }
            }
        } catch (_: Exception) {}
        return out
    }

    /**
     * تجميع الخطوط المتجاورة رأسياً وآفقياً في كتل (مثل مربع الحوار الواحد).
     */
    fun groupLines(lines: List<OcrLine>): List<OverlayBlock> {
        if (lines.isEmpty()) return emptyList()
        val sorted = lines.sortedWith(compareBy({ it.top }, { it.left }))
        val blocks = ArrayList<OverlayBlock>()
        val current = ArrayList<OcrLine>()

        fun flush() {
            if (current.isNotEmpty()) {
                blocks.add(makeBlock(current))
                current.clear()
            }
        }

        for (line in sorted) {
            val last = current.lastOrNull()
            if (last == null || linesAdjacent(last, line)) {
                current.add(line)
            } else {
                flush()
                current.add(line)
            }
        }
        flush()
        return blocks
    }

    private fun linesAdjacent(a: OcrLine, b: OcrLine): Boolean {
        val avgH = maxOf(1, (a.heightPx + b.heightPx) / 2)
        // الفارق الرأسي بين آخر سطر وأول سطر الجديد
        val verticalGap = if (b.top < a.bottom) 0 else b.top - a.bottom
        // لا يقع تبويب شاشة أكبر من ضعف ارتفاع السطر بينهما
        if (verticalGap > avgH * 1.1) return false
        // توافق أفقي: إما تجاوز أو مسافة صغيرة تحته
        val hOverlap = minOf(a.right, b.right) - maxOf(a.left, b.left)
        if (hOverlap > 0) return true
        val hGap = maxOf(a.left, b.left) - minOf(a.right, b.right)
        return hGap < avgH * 1.4
    }

    private fun makeBlock(lines: List<OcrLine>): OverlayBlock {
        val text = lines.joinToString(" ") { it.text }
        val left = lines.minOf { it.left }
        val top = lines.minOf { it.top }
        val right = lines.maxOf { it.right }
        val bottom = lines.maxOf { it.bottom }
        return OverlayBlock(text, left, top, right, bottom, lines)
    }
}
