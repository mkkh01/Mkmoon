package com.mkkh01.livegametranslator.ocr

/**
 * Text clean-up and fuzzy comparison helpers used between OCR and translation.
 * Pure Kotlin: no Android dependencies, fully unit tested.
 */
object TextNormalizer {

    private val whitespace = Regex("\\s+")
    private val letterWords = Regex("""\p{L}+""")
    private val repeatedPunctuation = Regex("[^\\p{L}\\p{N}\\s]{3,}")
    private val usefulShortLabels = setOf(
        "ok", "hp", "lv", "xp", "mp", "ap", "sp", "cp", "go", "no", "yes",
        "in", "on", "to", "of", "is", "it", "we", "he", "up", "at", "by",
        "do", "me", "my", "us", "vs", "if", "or", "am", "an", "be",
        "lvl", "new", "run", "use",
        "لا", "من", "في", "ما", "هو", "هي", "يا", "مع",
    )
    private val labelWithCounter = Regex("^(hp|lv|xp|mp|ap|sp|cp)\\s*[:.]?\\s*\\d{1,5}$")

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

    /**
     * Removes OCR-only noise before a line reaches a translation engine.
     * Standalone counters and symbol-only tokens are not useful as translated text.
     */
    fun sanitizeForTranslation(raw: String): String {
        val normalized = normalize(raw)
        if (normalized.isEmpty()) return ""

        val standaloneNoise = Regex("""(?:^|\s)(?:[+\-×÷:;!?_~|/\\]+)(?=$|\s)""")
        val cleaned = standaloneNoise.replace(normalized, " ")
            .replace(Regex("""[•◆◇●○▪▫■□]+"""), " ")
            .replace(Regex("""\uFFFD+"""), " ")
            .replace(whitespace, " ")
            .trim()

        val letters = letterCount(cleaned)
        val alphanumeric = cleaned.count { it.isLetterOrDigit() }
        if (letters == 0 || (alphanumeric > 0 && letters.toFloat() / alphanumeric < 0.35f)) return ""
        return cleaned
    }

    /** A minimal screen-display check, intentionally independent from translation suitability. */
    fun isDisplayableOcrText(text: String): Boolean {
        val normalized = normalize(text)
        return normalized.any { it.isLetterOrDigit() }
    }

    /**
     * Returns a short rejection reason so capture diagnostics can distinguish OCR confidence from
     * linguistic filtering. Missing confidence is not treated as a low score; tracker stability
     * supplies the second independent check for those observations.
     */
    fun translationRejectionReason(
        raw: String,
        confidence: Float? = null,
        minConfidence: Float = 0.48f,
        minLetters: Int = 2,
    ): String? {
        if (confidence != null && (!confidence.isFinite() || confidence !in minConfidence..1f)) {
            return "confidence"
        }
        val cleaned = sanitizeForTranslation(raw)
        if (!isDisplayableOcrText(cleaned)) return "not_displayable"
        if (!isPlausibleLanguageText(cleaned)) return "linguistic_shape"
        if (!isTranslatable(cleaned, minLetters)) return "not_translatable"
        return null
    }

    /** Rejects symbol/digit noise without relying on English vowel patterns or dictionaries. */
    fun isPlausibleLanguageText(text: String): Boolean {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return false
        val letters = letterCount(normalized)
        val digits = normalized.count { it.isDigit() }
        val symbols = normalized.length - letters - digits -
            normalized.count { it.isWhitespace() }
        if (letters == 0) return false
        val alphanumeric = letters + digits
        if (letters.toFloat() / alphanumeric < 0.35f) return false
        if (symbols.toFloat() / normalized.length.coerceAtLeast(1) > 0.35f) return false

        val words = letterWords.findAll(normalized).map { it.value }.toList()
        if (words.isEmpty()) return false
        if (normalized.lowercase() in usefulShortLabels || labelWithCounter.matches(normalized.lowercase())) return true
        if (words.any { it.length >= 2 }) return true
        // Single-character fragments are accepted only as part of a multi-token label with
        // enough alphabetic content; repeated captures then provide independent confirmation.
        return words.size >= 2 && letters >= 4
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
        val letters = letterCount(normalized)
        if (letters == 0) return false

        val compact = normalized.lowercase()
        if (compact in usefulShortLabels || labelWithCounter.matches(compact)) return true
        if (letters < maxOf(minLetters, 3)) return false

        val words = letterWords.findAll(normalized).map { it.value }.toList()
        val hasUsefulWord = words.any { it.length >= 2 }
        val isAcronym = words.size == 1 && words.single().length >= 3 &&
            words.single() == words.single().uppercase()
        if (!hasUsefulWord && !isAcronym) return false

        val alphanumeric = normalized.count { it.isLetterOrDigit() }
        val letterRatio = letters.toFloat() / normalized.length
        val digitRatio = normalized.count { it.isDigit() }.toFloat() / normalized.length
        val hasRepeatedPunctuation = repeatedPunctuation.containsMatchIn(normalized)
        return alphanumeric >= 3 && letterRatio >= 0.35f && digitRatio <= 0.55f &&
            !hasRepeatedPunctuation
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
