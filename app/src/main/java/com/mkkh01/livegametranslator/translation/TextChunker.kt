package com.mkkh01.livegametranslator.translation

/**
 * Splits recognised screen text into request-sized chunks without cutting words in half.
 *
 * The public Google endpoint rejects very long queries, and a paragraph cropped from a PDF can be
 * far longer than that limit, so the text is split on sentence boundaries first and on word
 * boundaries second.
 *
 * Pure Kotlin, unit tested.
 */
object TextChunker {

    const val DEFAULT_MAX_CHARS = 900

    fun chunk(text: String, maxChars: Int = DEFAULT_MAX_CHARS): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= maxChars) return listOf(clean)

        val sentences = splitSentences(clean)
        val chunks = ArrayList<String>()
        val builder = StringBuilder()
        for (sentence in sentences) {
            if (sentence.length > maxChars) {
                if (builder.isNotEmpty()) {
                    chunks.add(builder.toString().trim())
                    builder.setLength(0)
                }
                chunks.addAll(splitOnWords(sentence, maxChars))
                continue
            }
            if (builder.isNotEmpty() && builder.length + 1 + sentence.length > maxChars) {
                chunks.add(builder.toString().trim())
                builder.setLength(0)
            }
            if (builder.isNotEmpty()) builder.append(' ')
            builder.append(sentence)
        }
        if (builder.isNotEmpty()) chunks.add(builder.toString().trim())
        return chunks.filter { it.isNotBlank() }
    }

    private fun splitSentences(text: String): List<String> {
        val result = ArrayList<String>()
        val builder = StringBuilder()
        for (index in text.indices) {
            val ch = text[index]
            builder.append(ch)
            val isTerminator = ch == '.' || ch == '!' || ch == '?' || ch == ':' || ch == '\n'
            if (isTerminator) {
                val next = text.getOrNull(index + 1)
                if (next == null || next.isWhitespace()) {
                    result.add(builder.toString().trim())
                    builder.setLength(0)
                }
            }
        }
        if (builder.isNotBlank()) result.add(builder.toString().trim())
        return result.filter { it.isNotBlank() }
    }

    private fun splitOnWords(text: String, maxChars: Int): List<String> {
        val chunks = ArrayList<String>()
        val builder = StringBuilder()
        for (word in text.split(' ')) {
            if (builder.isNotEmpty() && builder.length + 1 + word.length > maxChars) {
                chunks.add(builder.toString().trim())
                builder.setLength(0)
            }
            if (builder.isNotEmpty()) builder.append(' ')
            builder.append(word)
        }
        if (builder.isNotBlank()) chunks.add(builder.toString().trim())
        return chunks
    }
}
