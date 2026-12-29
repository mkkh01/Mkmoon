package com.mkkh01.livegametranslator.translation

data class TranslationLanguage(
    val code: String,
    val displayName: String,
    /** Supported by the bundled on-device ML Kit translation models. */
    val onDevice: Boolean = true,
)

object Languages {
    const val AUTO = "auto"

    val all: List<TranslationLanguage> = listOf(
        TranslationLanguage("ar", "العربية"),
        TranslationLanguage("en", "الإنجليزية"),
        TranslationLanguage("fr", "الفرنسية"),
        TranslationLanguage("de", "الألمانية"),
        TranslationLanguage("es", "الإسبانية"),
        TranslationLanguage("it", "الإيطالية"),
        TranslationLanguage("pt", "البرتغالية"),
        TranslationLanguage("ru", "الروسية"),
        TranslationLanguage("tr", "التركية"),
        TranslationLanguage("ja", "اليابانية"),
        TranslationLanguage("ko", "الكورية"),
        TranslationLanguage("zh", "الصينية"),
        TranslationLanguage("hi", "الهندية"),
        TranslationLanguage("id", "الإندونيسية"),
        TranslationLanguage("th", "التايلاندية"),
        TranslationLanguage("vi", "الفيتنامية"),
        TranslationLanguage("fa", "الفارسية", onDevice = false),
        TranslationLanguage("ur", "الأردية"),
        TranslationLanguage("nl", "الهولندية"),
        TranslationLanguage("pl", "البولندية"),
        TranslationLanguage("uk", "الأوكرانية"),
        TranslationLanguage("sv", "السويدية"),
        TranslationLanguage("da", "الدنماركية"),
        TranslationLanguage("fi", "الفنلندية"),
        TranslationLanguage("cs", "التشيكية"),
        TranslationLanguage("ro", "الرومانية"),
        TranslationLanguage("el", "اليونانية"),
        TranslationLanguage("hu", "الهنغارية"),
        TranslationLanguage("bg", "البلغارية"),
        TranslationLanguage("sw", "السواحيلية"),
    )

    fun byCode(code: String): TranslationLanguage? = all.firstOrNull { it.code == code }

    fun displayName(code: String): String = when (code) {
        AUTO -> "كشف تلقائي"
        else -> byCode(code)?.displayName ?: code
    }

    fun sourceOptions(): List<TranslationLanguage> =
        listOf(TranslationLanguage(AUTO, "كشف تلقائي")) + all

    fun targetOptions(): List<TranslationLanguage> = all

    /** Heuristic fallback used when on-device language identification is unavailable. */
    fun guessFromScript(text: String): String {
        var arabic = 0
        var latin = 0
        var cyrillic = 0
        var han = 0
        var hangul = 0
        var kana = 0
        for (ch in text) {
            when (ch.code) {
                in 0x0600..0x06FF -> arabic++
                in 0x0041..0x024F -> latin++
                in 0x0400..0x04FF -> cyrillic++
                in 0x4E00..0x9FFF -> han++
                in 0xAC00..0xD7AF -> hangul++
                in 0x3040..0x30FF -> kana++
            }
        }
        return when {
            arabic > 0 && arabic >= latin -> "ar"
            han > 0 -> "zh"
            kana > 0 -> "ja"
            hangul > 0 -> "ko"
            cyrillic > 0 && cyrillic > latin -> "ru"
            else -> "en"
        }
    }
}
