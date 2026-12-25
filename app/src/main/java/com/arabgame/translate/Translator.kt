package com.arabgame.translate

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

/**
 * مترجم بسيط عبر الإنترنت (الإصدار الأول).
 * يستخدم خدمة MyMemory المجانية التي لا تتطلب مفتاح API.
 *
 * لاحقاً يمكن استبدال translate() بخدمة أخرى (Google / DeepL / LibreTranslate)
 * دون تغيير باقي الكود.
 */
object Translator {
    private const val TAG = "Translator"
    private const val ENDPOINT = "https://api.mymemory.translated.net/get"

    suspend fun translate(text: String, src: String = "en", dst: String = "ar"): String {
        if (text.isBlank()) return ""
        return withContext(Dispatchers.IO) {
            try {
                val url =
                    "$ENDPOINT?q=${URLEncoder.encode(text, "UTF-8")}&langpair=${src}|${dst}"
                val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "ArabGameTranslate/1.0")
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val json = JSONObject(body)
                // تحقق من وجود responseData
                val data = json.optJSONObject("responseData") ?: return@withContext text
                val result = data.optString("translatedText")
                if (result.isNullOrBlank()) text else result
            } catch (e: Exception) {
                Log.e(TAG, "translate failed: ${e.message}")
                text
            }
        }
    }
}
