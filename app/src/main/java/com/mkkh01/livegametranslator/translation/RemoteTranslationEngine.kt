package com.mkkh01.livegametranslator.translation

import com.mkkh01.livegametranslator.util.Logx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Optional engine that sends *only the recognised text* (never screenshots) to a
 * LibreTranslate-compatible server owned by the user.
 *
 * There is no API key inside the app: the URL and the optional key are entered by the user and
 * stored locally.
 */
class RemoteTranslationEngine(
    private val baseUrl: String,
    private val apiKey: String = "",
    private val timeoutMs: Int = 8_000,
) : TranslationEngine {

    override val id: String = ID
    override val requiresNetwork: Boolean = true

    override suspend fun prepare(sourceLanguage: String, targetLanguage: String) = Unit

    override suspend fun translate(request: TranslationRequest): TranslationResult =
        withContext(Dispatchers.IO) {
            val endpoint = baseUrl.trim().trimEnd('/').ifEmpty {
                throw TranslationException("MISSING_URL", "لم يتم إعداد عنوان الخادم")
            } + "/translate"
            val body = buildString {
                append("q=").append(encode(request.text))
                append("&source=").append(encode(request.sourceLanguage))
                append("&target=").append(encode(request.targetLanguage))
                append("&format=text")
                if (apiKey.isNotBlank()) append("&api_key=").append(encode(apiKey))
            }
            val connection = try {
                URL(endpoint).openConnection() as HttpURLConnection
            } catch (error: Exception) {
                throw TranslationException("BAD_URL", "عنوان الخادم غير صالح", error)
            }
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = timeoutMs
                connection.readTimeout = timeoutMs
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                connection.setRequestProperty("Accept", "application/json")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val status = connection.responseCode
                val payload = (if (status in 200..299) connection.inputStream else connection.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    throw TranslationException("HTTP_$status", "استجابة الخادم: $status")
                }
                val translated = JSONObject(payload).optString("translatedText")
                if (translated.isBlank()) {
                    throw TranslationException("EMPTY_RESULT", "نتيجة ترجمة فارغة")
                }
                TranslationResult(text = translated.trim(), engineId = id)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: TranslationException) {
                throw error
            } catch (error: IOException) {
                Logx.w("remote translation failed", error)
                throw TranslationException("NETWORK", "تعذر الوصول إلى خادم الترجمة", error)
            } catch (error: Throwable) {
                throw TranslationException("REMOTE_FAILED", "فشلت الترجمة عن بعد", error)
            } finally {
                connection.disconnect()
            }
        }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        const val ID = "remote-libretranslate-v1"
    }
}
