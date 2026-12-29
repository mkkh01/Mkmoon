package com.mkkh01.livegametranslator.translation

import com.google.mlkit.nl.languageid.LanguageIdentification
import com.mkkh01.livegametranslator.util.awaitResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Detects the language of an OCR block when the user selected "auto". */
interface SourceLanguageDetector {
    suspend fun detect(text: String): String
}

/**
 * ML Kit language identification (on-device, ~1 MB model).
 * Falls back to a script-based heuristic if the model is unavailable.
 */
class MlKitSourceLanguageDetector : SourceLanguageDetector {

    private val client by lazy { LanguageIdentification.getClient() }

    override suspend fun detect(text: String): String = withContext(Dispatchers.Default) {
        val heuristic = Languages.guessFromScript(text)
        if (text.length < 12) return@withContext heuristic
        val identified = runCatching { client.identifyLanguage(text).awaitResult() }.getOrNull()
        if (identified.isNullOrBlank() || identified == "und") heuristic else identified
    }
}
