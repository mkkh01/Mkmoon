package com.arabgame.translate

import android.util.Log
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.text.Charsets.UTF_8

/**
 * محرك الترجمة EN→AR.
 *
 * الأولوية: ML Kit On-Device Translation (بدون إرسال نصوص إلى أي خادم).
 * عند فشل النموذج المحلي (غير محمّل / بدون شبكة)، نستخدم MyMemory كخيار احتياطي مجاني.
 * لا ترسل أي صورة شاشة إلى أي خادم — النص المترجم فقط.
 */
object Translator {

    private const val TAG = "Translator"
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 10000
    private const val MAX_CHARS = 1500

    private var mlkitTranslator: Translator? = null
    private var mlkitFailed = false

    /**
     * بدء تحميل النموذج المحلي في الخلفية عند بدء الخدمة.
     * لا يحجب، ولا يرسل أي بيانات.
     */
    fun ensureModel() {
        try {
            val translator = getOrCreateMlKit() ?: return
            // نحاول تحميل النموذج على أي شبكة متصلة (Wi-Fi أو بيانات)
            val conditions = DownloadConditions.Builder()
                // تجنّب تقييد الشبكة — النموذج حوالي 30MB ويُحمّل مرة واحدة
                .build()
            translator.downloadModelIfNeeded(conditions)
                .addOnSuccessListener { Log.i(TAG, "ML Kit translation model ready") }
                .addOnFailureListener { e2 ->
                    Log.e(TAG, "ML Kit model download failed: ${e2.message}")
                    mlkitFailed = true
                }
        } catch (_: Exception) {}
    }

    fun close() {
        try { mlkitTranslator?.close() } catch (_: Exception) {}
        mlkitTranslator = null
    }

    private fun getOrCreateMlKit(): Translator? {
        if (mlkitTranslator != null) return mlkitTranslator
        if (mlkitFailed) return null
        try {
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.ARABIC)
                .build()
            mlkitTranslator = Translation.getClient(options)
            return mlkitTranslator
        } catch (e: Exception) {
            Log.e(TAG, "ML Kit init failed: ${e.message}")
            mlkitFailed = true
            return null
        }
    }

    /**
     * ترجمة النص في الخلفية. يُرجع النص المترجم.
     * في حال الفشل يُرجع النص الأصلي (لا تُبنى الترجمة على خطأ).
     */
    fun translate(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.isArabicText()) return trimmed

        val limited = if (trimmed.length > MAX_CHARS) trimmed.take(MAX_CHARS) else trimmed

        // 1) ML Kit on-device
        try {
            val ml = translateMlKit(limited)
            if (ml != null && ml.isNotBlank()) return ml
        } catch (_: Exception) {}

        // 2) Fallback: MyMemory عبر الإنترنت (نص فقط، لا صور)
        try {
            val mm = translateMyMemory(limited)
            if (mm != null && mm.isNotBlank() && mm != trimmed) return mm
        } catch (_: Exception) {}

        // 3) آخر خيار — نعيد النص الأصلي (صدق وليس ترجمة زائفة)
        return trimmed
    }

    private fun translateMlKit(text: String): String? {
        val translator = getOrCreateMlKit() ?: return null
        return runCatching {
            kotlinx.coroutines.runBlocking {
                withTimeoutOrNull(12000) {
                    suspendCoroutine<String?> { cont ->
                        translator.translate(text)
                            .addOnSuccessListener { cont.resume(it) }
                            .addOnFailureListener { cont.resume(null) }
                    }
                }
            }
        }.getOrNull()
    }

    private fun translateMyMemory(text: String): String? {
        try {
            val encoded = URLEncoder.encode(text, UTF_8)
            val url = URL("https://api.mymemory.translated.net/get?q=$encoded&langpair=en|ar")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "GET"
            conn.connect()
            if (conn.responseCode != 200) return null
            val body = BufferedReader(InputStreamReader(conn.inputStream, UTF_8)).use { it.readText() }
            return parseMyMemory(body)
        } catch (e: Exception) {
            Log.e(TAG, "MyMemory failed: ${e.message}")
            return null
        }
    }

    private fun parseMyMemory(body: String): String? {
        try {
            val json = org.json.JSONObject(body)
            val data = json.optJSONObject("responseData") ?: return null
            val translated = data.optString("translatedText")
            if (translated.isBlank()) return null
            return translated
        } catch (_: Exception) {
            return null
        }
    }
}

private fun String.isArabicText(): Boolean {
    if (isEmpty()) return false
    val arabic = count { it.code in 0x0600..0x06FF || it.code in 0x0750..0x077F || it.code in 0x08A0..0x08FF }
    val total = count { it.isLetterOrDigit() }
    return total >= 2 && arabic >= total * 0.6
}
