package com.mkkh01.livegametranslator.translation

import android.text.Html
import com.mkkh01.livegametranslator.util.Logx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Public MyMemory endpoint used as a no-key online fallback.
 * Only extracted text is sent. The free tier is quota-limited.
 */
class MyMemoryTranslationEngine(
    private val timeoutMs: Int = 8_000,
    private val maxChars: Int = TextChunker.DEFAULT_MAX_CHARS,
) : TranslationEngine {

    override val id: String = ID
    override val requiresNetwork: Boolean = true

    override suspend fun prepare(sourceLanguage: String, targetLanguage: String) = Unit

    override suspend fun translate(request: TranslationRequest): TranslationResult =
        withContext(Dispatchers.IO) {
            val source = normalize(request.sourceLanguage)
            val target = normalize(request.targetLanguage)
            if (source == target) return@withContext TranslationResult(request.text, id)

            val chunks = TextChunker.chunk(request.text, maxChars)
            if (chunks.isEmpty()) throw TranslationException("EMPTY_INPUT", "لا يوجد نص للترجمة")
            val translated = chunks.joinToString(" ") { translateChunk(it, source, target) }.trim()
            if (translated.isBlank()) throw TranslationException("EMPTY_RESULT", "نتيجة ترجمة فارغة")
            TranslationResult(text = translated, engineId = id)
        }

    private fun translateChunk(text: String, source: String, target: String): String {
        val langPair = "$source|$target"
        val url = URL(
            "https://api.mymemory.translated.net/get" +
                "?q=" + URLEncoder.encode(text, "UTF-8") +
                "&langpair=" + URLEncoder.encode(langPair, "UTF-8"),
        )
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "LiveGameTranslator/1.0")
        }
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw TranslationException(
                    "HTTP_$code",
                    if (code == 429) "تم تجاوز حد MyMemory مؤقتًا (429)" else "فشل MyMemory ($code)",
                )
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val parsed = JSONObject(body)
            val responseStatus = parsed.optInt("responseStatus", 200)
            if (responseStatus != 200) {
                throw TranslationException(
                    "MYMEMORY_$responseStatus",
                    parsed.optString("responseDetails").ifBlank { "فشل MyMemory" },
                )
            }
            val translated = parsed.optJSONObject("responseData")
                ?.optString("translatedText")
                ?.trim()
                .orEmpty()
            if (translated.isBlank() || translated.equals(text, ignoreCase = true)) {
                throw TranslationException("EMPTY_RESULT", "نتيجة MyMemory فارغة")
            }
            return Html.fromHtml(translated, Html.FROM_HTML_MODE_LEGACY).toString().trim()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: TranslationException) {
            throw error
        } catch (error: Throwable) {
            Logx.w("MyMemory translation failed: ${error.message}")
            throw TranslationException("NETWORK_FAILED", "تعذر الوصول إلى MyMemory", error)
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private fun normalize(language: String): String = language.substringBefore('-').lowercase()

    companion object {
        const val ID = "mymemory-v1"
    }
}
