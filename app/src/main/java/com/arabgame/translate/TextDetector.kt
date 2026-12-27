package com.arabgame.translate

import kotlin.math.abs

/**
 * مستطيل بسيط مستقل عن Android SDK لتسهيل الاختبار والتمرير الآمن بين الطبقات.
 */
data class OcrRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

/**
 * صف واحد اكتشفه OCR مع إحداثياته على الشاشة وثقة الـ OCR.
 * [confidence] = 0f يعني «غير متاح» (يُعوّض بفحص لغوي في TextFilteringEngine).
 */
data class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val blockIndex: Int = -1,
    val confidence: Float = 0f
) {
    val heightPx: Int get() = (bottom - top).coerceAtLeast(0)
    val widthPx: Int get() = (right - left).coerceAtLeast(0)
    val key: String get() = TextDetector.normalizeKey(text)
    val rect: OcrRect get() = OcrRect(left, top, right, bottom)
}

/**
 * مجموعة خطوط متجاورة في نفس المنطقة (مثلاً فقرة حوار أو عنوان أو زر).
 */
data class OverlayBlock(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val lines: List<OcrLine>
) {
    val heightPx: Int get() = (bottom - top).coerceAtLeast(0)
    val widthPx: Int get() = (right - left).coerceAtLeast(0)
    val key: String get() = TextDetector.normalizeKey(text)
    val rect: OcrRect get() = OcrRect(left, top, right, bottom)

    fun contains(line: OcrLine): Boolean =
        left <= line.left && line.left <= right &&
        top <= line.top && line.top <= bottom
}

/**
 * استخراج النصوص من نتيجة OCR (ML Kit) وتجميع الخطوط المتجاورة في كتل متماسكة
 * مع منع دمج الأزرار أو الأعمدة المتجاورة أفقياً.
 */
object TextDetector {

    /**
     * استخراج الخطوط من ML Kit مع تحجيم الإحداثيات تلقائياً إذا صُغّرت صورة الإدخال.
     */
    fun detect(
        visionText: com.google.mlkit.vision.text.Text?,
        srcWidth: Int = 0,
        srcHeight: Int = 0,
        dstWidth: Int = 0,
        dstHeight: Int = 0
    ): List<OcrLine> {
        val out = ArrayList<OcrLine>()
        if (visionText == null) return out
        val shouldScale = srcWidth > 0 && srcHeight > 0 && dstWidth > 0 && dstHeight > 0 &&
            (srcWidth != dstWidth || srcHeight != dstHeight)
        try {
            val blocks = visionText.textBlocks
            for ((blockIdx, block) in blocks.withIndex()) {
                val lines = block.lines
                for (line in lines) {
                    val box = line.boundingBox ?: continue
                    val text = cleanOcrLine(line.text)
                    if (text.length < 2) continue
                    if (box.width() <= 0 || box.height() <= 0) continue
                    // ثقة OCR من ML Kit (قد تكون غير متاحة → 0f)
                    val confidence = try {
                        val c = line.confidence
                        if (c != null && c > 0f) c else 0f
                    } catch (_: Exception) {
                        0f
                    }
                    val scaled = if (shouldScale) {
                        scaleRect(
                            OcrRect(box.left, box.top, box.right, box.bottom),
                            srcWidth, srcHeight, dstWidth, dstHeight
                        )
                    } else {
                        OcrRect(box.left, box.top, box.right, box.bottom)
                    }
                    if (scaled.width < 12 || scaled.height < 8) continue
                    val letterCount = text.count { it.isLetterOrDigit() }
                    if (letterCount < 2) continue
                    out.add(
                        OcrLine(
                            text = text,
                            left = scaled.left,
                            top = scaled.top,
                            right = scaled.right,
                            bottom = scaled.bottom,
                            blockIndex = blockIdx,
                            confidence = confidence
                        )
                    )
                }
            }
        } catch (_: Exception) {}
        return out
    }

    /**
     * تنظيف بسيط لضوضاء OCR (المسافات الزائدة وعلامات السطور الغريبة).
     */
    fun cleanOcrLine(raw: String?): String {
        if (raw == null) return ""
        return raw.replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * مفتاح تطبيع ثابت لتجنب إعادة ترجمة نفس النص بسبب اختلاف المسافات أو علامات الترقيم الطرفية أو حالة الأحرف.
     */
    fun normalizeKey(text: String): String {
        return text.lowercase()
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', ',', ':', ';', '!', '?', '…', '·', '•')
            .trim()
    }

    /**
     * تحجيم مستطيل من إحداثيات صورة OCR إلى إحداثيات الشاشة الحقيقية.
     */
    fun scaleRect(rect: OcrRect, srcWidth: Int, srcHeight: Int, dstWidth: Int, dstHeight: Int): OcrRect {
        if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) return rect
        val sx = dstWidth.toFloat() / srcWidth.toFloat()
        val sy = dstHeight.toFloat() / srcHeight.toFloat()
        return OcrRect(
            left = (rect.left * sx).toInt().coerceIn(0, dstWidth),
            top = (rect.top * sy).toInt().coerceIn(0, dstHeight),
            right = (rect.right * sx).toInt().coerceIn(0, dstWidth),
            bottom = (rect.bottom * sy).toInt().coerceIn(0, dstHeight)
        )
    }

    /**
     * تجميع الخطوط المتجاورة باستخدام عنقدة مكانية (clustering) بدلاً من مقارنة lastOrNull فقط،
     * لضمان عدم دمج عناصر متقابلة أفقياً (مثل Play | Settings) وعدم دمج أزرار قائمة عمودية متراصة.
     */
    fun groupLines(lines: List<OcrLine>): List<OverlayBlock> {
        if (lines.isEmpty()) return emptyList()
        val remaining = lines.sortedWith(compareBy({ it.top }, { it.left })).toMutableList()
        val clusters = ArrayList<MutableList<OcrLine>>()

        while (remaining.isNotEmpty()) {
            val seed = remaining.removeAt(0)
            val cluster = ArrayList<OcrLine>()
            cluster.add(seed)

            var addedAny = true
            while (addedAny) {
                addedAny = false
                val it = remaining.iterator()
                while (it.hasNext()) {
                    val candidate = it.next()
                    if (cluster.any { member -> shouldMerge(member, candidate) }) {
                        cluster.add(candidate)
                        it.remove()
                        addedAny = true
                    }
                }
            }
            clusters.add(cluster)
        }

        return clusters.map { makeBlock(it) }
            .sortedWith(compareBy({ it.top }, { it.left }))
    }

    private fun isShortButtonLike(line: OcrLine): Boolean {
        val t = line.text.trim()
        val words = t.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size > 2) return false
        if (t.length > 16) return false
        // إذا كان السطر ينتهي بعلامة ترقيم جملة مستمرة فهو غالباً جزء من نص
        if (t.endsWith(",") || t.endsWith(".") || t.endsWith("?") || t.endsWith("!")) return false
        return true
    }

    private fun shouldMerge(a: OcrLine, b: OcrLine): Boolean {
        val avgH = maxOf(1, (a.heightPx + b.heightPx) / 2)
        // اختلاف كبير في حجم الخط → غالباً عنوان منفصل عن نص صغير أو عنصر HUD مختلف
        val hRatio = maxOf(a.heightPx, b.heightPx).toFloat() / maxOf(1, minOf(a.heightPx, b.heightPx)).toFloat()
        if (hRatio > 1.65f) return false

        // إذا كانا في نفس السطر الأفقي تقريباً → لا ندمجهما إلا إذا كانا قريبين جداً (كلمتان من نفس الجملة)
        val verticalOverlap = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        if (verticalOverlap > avgH * 0.4f) {
            val hGap = maxOf(a.left, b.left) - minOf(a.right, b.right)
            return hGap in -avgH..(avgH * 0.95f).toInt()
        }

        // سطران متتاليان عمودياً: نتحقق من الفارق الرأسي والتوافق الأفقي
        val verticalGap = if (b.top >= a.bottom) b.top - a.bottom else a.top - b.bottom
        val bothShort = isShortButtonLike(a) && isShortButtonLike(b)
        val sameMlBlock = a.blockIndex >= 0 && b.blockIndex >= 0 && a.blockIndex == b.blockIndex

        // منع دمج أزرار القوائم العمودية (PLAY / SHOP / SETTINGS / QUIT)
        if (bothShort && !sameMlBlock) return false
        val maxGapFactor = if (bothShort) 0.50f else 0.95f
        if (verticalGap > (avgH * maxGapFactor).toInt()) return false

        val hOverlap = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val minW = maxOf(1, minOf(a.widthPx, b.widthPx))
        if (hOverlap > 0 && (hOverlap.toFloat() / minW >= 0.25f || sameMlBlock)) {
            return true
        }
        // محاذاة يسرى أو مركزية قريبة لسطرين من نفس الفقرة داخل نفس كتلة ML Kit
        val leftAligned = abs(a.left - b.left) <= avgH * 1.4
        val centerAligned = abs(a.rect.centerX - b.rect.centerX) <= avgH * 1.8
        return sameMlBlock && (leftAligned || centerAligned)
    }

    private fun makeBlock(lines: List<OcrLine>): OverlayBlock {
        // ترتيب الأسطر داخل الكتلة: من الأعلى إلى الأسفل، ثم من اليسار إلى اليمين
        val ordered = lines.sortedWith { a, b ->
            val avgH = maxOf(1, (a.heightPx + b.heightPx) / 2)
            if (abs(a.top - b.top) <= avgH * 0.45f) {
                a.left.compareTo(b.left)
            } else {
                a.top.compareTo(b.top)
            }
        }
        val text = ordered.joinToString(" ") { it.text }.replace(Regex("\\s+"), " ").trim()
        val left = ordered.minOf { it.left }
        val top = ordered.minOf { it.top }
        val right = ordered.maxOf { it.right }
        val bottom = ordered.maxOf { it.bottom }
        return OverlayBlock(text, left, top, right, bottom, ordered)
    }

    /**
     * تصفية النصوص المفيدة داخل الألعاب والتطبيقات، واستبعاد:
     * - النصوص الصغيرة جداً / الضوضاء
     * - الأرقام البحتة والوقت والرموز (مثل 12:30، 999، |||)
     * - النصوص التي هي بالفعل بلغة الهدف (مثل العربية عند الترجمة إلى العربية)
     */
    fun isRelevantGameText(block: OverlayBlock, targetLang: String = "ar"): Boolean {
        return isRelevantText(block.text, block.widthPx, block.heightPx, targetLang)
    }

    fun isRelevantText(
        rawText: String,
        widthPx: Int,
        heightPx: Int,
        targetLang: String = "ar"
    ): Boolean {
        // دعم النصوص الصغيرة داخل الألعاب (12px ارتفاعاً فأكثر)
        if (heightPx < 12 || widthPx < 20) return false
        val text = rawText.trim()
        if (text.length < 2) return false

        val letters = text.count { it.isLetter() }
        val digits = text.count { it.isDigit() }
        val symbols = text.count { !it.isLetterOrDigit() && !it.isWhitespace() }

        // استبعاد الأرقام/الرموز البحتة (مثل 100%, 12:45, 50/100)
        if (letters < 2) return false
        if (symbols > letters + digits) return false

        // استبعاد سلاسل الضوضاء المكررة (مثل IIII أو llll فقط؟ نتحقق من الرموز)
        val nonSpace = text.filter { !it.isWhitespace() }
        if (nonSpace.length >= 3 && nonSpace.toSet().size == 1 && !nonSpace[0].isLetter()) return false

        // إذا كانت لغة الهدف عربية، نتخطى النصوص التي غالبيتها عربية
        if (targetLang.equals("ar", ignoreCase = true)) {
            val arabicChars = text.count { it.isArabicChar() }
            val latinChars = text.count { it in 'a'..'z' || it in 'A'..'Z' }
            if (arabicChars > 0 && arabicChars >= latinChars) return false
        }

        return true
    }

    fun isMostlyArabic(text: String): Boolean {
        if (text.isBlank()) return false
        val arabic = text.count { it.isArabicChar() }
        val totalLetters = text.count { it.isLetter() }
        return totalLetters >= 1 && arabic.toFloat() / totalLetters.toFloat() >= 0.5f
    }

    /**
     * هل النصان متشابهان جداً (تذبذب OCR بسيط مثل "." في النهاية) لتجنب إعادة الترجمة؟
     */
    fun isSimilarKey(a: String, b: String): Boolean {
        val na = normalizeForCompare(a)
        val nb = normalizeForCompare(b)
        if (na == nb) return true
        if (na.isEmpty() || nb.isEmpty()) return false
        val maxLen = maxOf(na.length, nb.length)
        if (abs(na.length - nb.length) > maxOf(2, maxLen / 5)) return false
        val tokensA = na.split(" ").filter { it.isNotEmpty() }.toSet()
        val tokensB = nb.split(" ").filter { it.isNotEmpty() }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return false
        val inter = tokensA.intersect(tokensB).size.toFloat()
        val union = tokensA.union(tokensB).size.toFloat()
        return inter / union >= 0.85f
    }

    private fun normalizeForCompare(s: String): String {
        return s.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}

fun Char.isArabicChar(): Boolean {
    return code in 0x0600..0x06FF ||
        code in 0x0750..0x077F ||
        code in 0x08A0..0x08FF ||
        code in 0xFB50..0xFDFF ||
        code in 0xFE70..0xFEFF
}
