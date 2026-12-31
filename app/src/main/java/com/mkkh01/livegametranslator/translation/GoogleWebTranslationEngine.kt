package com.mkkh01.livegametranslator.translation

import com.mkkh01.livegametranslator.util.Logx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Higher-quality engine for users who accept sending the recognised **text** (never a screenshot)
 * over the network.
 *
 * Why it exists: the bundled offline model (ML Kit) is small and produces rough Arabic for long
 * sentences — that is a hard limit of a ~30 MB on-device model, not a bug. This engine uses the
 * public Google translate endpoint, which yields noticeably better Arabic.
 *
 * Properties, stated honestly:
 *  - no API key is embedded in the app (nothing to leak, nothing to rotate),
 *  - it is an *undocumented* endpoint: Google may change or block it at any time. If it fails the
 *    engine reports a clear error and [FallbackTranslationEngine] keeps working offline,
 *  - only recognised text is sent; screen images never leave the device,
 *  - text is split into sentence-sized chunks (see [TextChunker]) before it is sent.
 */
class GoogleWebTranslationEngine(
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

            val translated = StringBuilder()
            for (chunk in chunks) {
                val piece = translateChunk(chunk, source, target)
                if (translated.isNotEmpty()) translated.append(' ')
                translated.append(piece)
            }
            val result = translated.toString().trim()
            if (result.isEmpty()) throw TranslationException("EMPTY_RESULT", "نتيجة ترجمة فارغة")
            TranslationResult(text = result, engineId = id)
        }

    private fun translateChunk(text: String, source: String, target: String): String {
        val url = URL(
            "https://translate.googleapis.com/translate_a/single" +
                "?client=gtx&dt=t&sl=" + URLEncoder.encode(source, "UTF-8") +
                "&tl=" + URLEncoder.encode(target, "UTF-8") +
                "&q=" + URLEncoder.encode(text, "UTF-8"),
        )
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android) LiveGameTranslator")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw TranslationException(
                    "HTTP_$code",
                    if (code == 429) "خدمة الترجمة رفضت الطلبات مؤقتًا (429)" else "فشل الاتصال بخدمة الترجمة ($code)",
                )
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return parseTranslatedText(body)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: TranslationException) {
            throw error
        } catch (error: Throwable) {
            Logx.w("google translate failed: ${error.message}")
            throw TranslationException("NETWORK_FAILED", "تعذر الوصول إلى خدمة الترجمة، تحقق من الإنترنت", error)
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    /** Response shape: [[["translated","source",null,null,10]],null,"en",...] */
    internal fun parseTranslatedText(body: String): String {
        val root = runCatching { JSONArray(body) }.getOrNull()
            ?: throw TranslationException("PARSE_FAILED", "رد غير مفهوم من خدمة الترجمة")
        val sentences = root.optJSONArray(0)
            ?: throw TranslationException("PARSE_FAILED", "رد غير مفهوم من خدمة الترجمة")
        val builder = StringBuilder()
        for (index in 0 until sentences.length()) {
            val pair = sentences.optJSONArray(index) ?: continue
            val piece = pair.optString(0, "")
            if (piece.isNotEmpty()) builder.append(piece)
        }
        val text = builder.toString().trim()
        if (text.isEmpty()) throw TranslationException("EMPTY_RESULT", "نتيجة ترجمة فارغة")
        return text
    }

    private fun normalize(language: String): String = language.substringBefore('-').lowercase()

    companion object {
        const val ID = "google-web-v1"
    }
}

/**
 * Tries [primary] first and falls back to [secondary] (the offline model) when it fails.
 *
 * That combination gives the best of both: good Arabic while online, and a translation that still
 * appears when the connection drops instead of an empty screen.
 */
class FallbackTranslationEngine(
    private val primary: TranslationEngine,
    private val secondary: TranslationEngine,
) : TranslationEngine {

    override val id: String = "${primary.id}+fallback"
    override val requiresNetwork: Boolean = primary.requiresNetwork

    override suspend fun prepare(sourceLanguage: String, targetLanguage: String) {
        primary.prepare(sourceLanguage, targetLanguage)
    }

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        try {
            return primary.translate(request)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (primaryError: Throwable) {
            Logx.w("primary engine failed (${primaryError.message}), falling back to ${secondary.id}")
            val result = secondary.translate(request)
            return TranslationResult(
                text = result.text,
                engineId = result.engineId,
                fromCache = result.fromCache,
                degraded = true,
            )
        }
    }

}

/** Tries engines in order and stops on the first successful result. */
class ResilientFallbackEngine(
    private val engines: List<TranslationEngine>,
) : TranslationEngine {

    init {
        require(engines.isNotEmpty()) { "At least one translation engine is required" }
    }

    override val id: String = engines.joinToString("+") { it.id }
    override val requiresNetwork: Boolean = engines.any { it.requiresNetwork }

    override suspend fun prepare(sourceLanguage: String, targetLanguage: String) {
        engines.first().prepare(sourceLanguage, targetLanguage)
    }

    override suspend fun translate(request: TranslationRequest): TranslationResult {
        var lastError: Throwable? = null
        val failures = mutableListOf<String>()
        engines.forEachIndexed { index, engine ->
            try {
                val result = engine.translate(request)
                return if (index == 0) {
                    result
                } else {
                    TranslationResult(
                        text = result.text,
                        engineId = result.engineId,
                        fromCache = result.fromCache,
                        degraded = true,
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                lastError = error
                val code = (error as? TranslationException)?.code ?: error.javaClass.simpleName
                failures += "${engine.id.take(24)}:${code.take(40)}"
                Logx.w("translation engine ${engine.id} failed: ${error.message}")
            }
        }
        throw TranslationException(
            "ALL_ENGINES_FAILED",
            "فشلت محركات الترجمة: ${failures.joinToString("; ")}",
            lastError,
        )
    }
}
