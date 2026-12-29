package com.mkkh01.livegametranslator.ocr

/**
 * Text clean-up and fuzzy comparison helpers used between OCR and translation.
 * Pure Kotlin: no Android dependencies, fully unit tested.
 */
object TextNormalizer {

    private val whitespace = Regex("\\s+")

    /** Collapses whitespace, strips control characters and trims. */
    fun normalize(raw: String): String {
        if (raw.isEmpty()) return ""
        val builder = StringBuilder(raw.length)
        for (ch in raw) {
            val code = ch.code
            val mapped = when {
                code < 32 || code == 0x7F -> ' '
                ch == '\u00A0' -> ' '
                else -> ch
            }
            builder.append(mapped)
        }
        return whitespace.replace(builder.toString(), " ").trim()
    }

    /** Comparison key: lowercase, letters and digits only. */
    fun compact(text: String): String {
        val normalized = normalize(text).lowercase()
        val builder = StringBuilder(normalized.length)
        for (ch in normalized) {
            if (ch.isLetterOrDigit()) builder.append(ch)
        }
        return builder.toString()
    }

    fun letterCount(text: String): Int = text.count { it.isLetter() }

    /**
     * True when a block is worth translating: enough letters, not a bare number,
     * not a lone symbol or a UI counter.
     */
    fun isTranslatable(text: String, minLetters: Int = 3): Boolean {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return false
        if (letterCount(normalized) < minLetters) return false
        return true
    }

    /** 1.0 = identical, 0.0 = completely different. Levenshtein based ratio. */
    fun similarity(a: String, b: String): Float {
        if (a == b) return 1f
        if (a.isEmpty() || b.isEmpty()) return 0f
        val left = if (a.length > 256) a.substring(0, 256) else a
        val right = if (b.length > 256) b.substring(0, 256) else b
        val distance = levenshtein(left, right)
        val maxLen = maxOf(left.length, right.length)
        return 1f - distance.toFloat() / maxLen.toFloat()
    }

    /**
     * OCR outputs are noisy: "Loading.." vs "Loading…" or a single misread glyph must not be
     * treated as new dialogue, otherwise the overlay would re-translate the same line forever.
     */
    fun isPracticallySame(a: String, b: String, threshold: Float = 0.9f): Boolean {
        val ca = compact(a)
        val cb = compact(b)
        if (ca == cb) return true
        if (ca.isEmpty() || cb.isEmpty()) return false
        if (ca.length < 4 || cb.length < 4) return false
        return similarity(ca, cb) >= threshold
    }

    private fun levenshtein(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(
                    current[j - 1] + 1,
                    previous[j] + 1,
                    previous[j - 1] + cost,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }
}
