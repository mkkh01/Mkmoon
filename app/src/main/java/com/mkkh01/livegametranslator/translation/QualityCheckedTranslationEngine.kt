package com.mkkh01.livegametranslator.translation

/** Rejects obvious source-language leakage so a fallback can try another provider. */
class QualityCheckedTranslationEngine(
    private val delegate: TranslationEngine,
) : TranslationEngine {

    override val id: String = "${delegate.id}+quality-v1"
    override val requiresNetwork: Boolean = delegate.requiresNetwork

    override suspend fun prepare(sourceLanguage: String, targetLanguage: String) {
        delegate.prepare(sourceLanguage, targetLanguage)
    }

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        val result = delegate.translate(request)
        if (sameLanguage(request.sourceLanguage, request.targetLanguage)) return result

        if (request.targetLanguage.substringBefore('-').equals("ar", ignoreCase = true)) {
            val letters = result.text.count { it.isLetter() }
            val arabicLetters = result.text.count { it.isArabicLetter() }
            if (letters == 0 || arabicLetters.toFloat() / letters < MIN_ARABIC_LETTER_RATIO) {
                throw TranslationException(
                    "LOW_QUALITY_RESULT",
                    "النص المعاد ليس ترجمة عربية مفهومة؛ جرت محاولة استخدام محرك آخر",
                )
            }
        }
        return result
    }

    override fun close() = delegate.close()

    private fun sameLanguage(source: String, target: String): Boolean =
        source.substringBefore('-').equals(target.substringBefore('-'), ignoreCase = true)

    private fun Char.isArabicLetter(): Boolean =
        isLetter() && (code in 0x0600..0x06FF || code in 0x0750..0x077F || code in 0x08A0..0x08FF)

    private companion object {
        const val MIN_ARABIC_LETTER_RATIO = 0.35f
    }
}
