package com.arabgame.translate

import android.util.Log
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator as MlKitTranslator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

enum class ModelState {
    IDLE,
    DOWNLOADING,
    READY,
    UNAVAILABLE
}

data class TranslationResult(
    val translatedText: String?,
    val engine: String,
    val error: String? = null
) {
    val isSuccess: Boolean get() = !translatedText.isNullOrBlank()
}

/**
 * محرك الترجمة متعدد المصادر (مجاني بدون APIs مدفوعة):
 * 1) ML Kit On-Device Translation (أولوية قصوى: سريع، مجاني، بدون إنترنت بعد التحميل، خصوصية كاملة).
 * 2) Google Translate web endpoint (احتياطي مجاني يعطي ترجمة عربية طبيعية جداً للألعاب).
 * 3) MyMemory API (احتياطي ثانٍ مجاني مع فحص صارم لحالة الاستجابة وفك ترميز HTML entities).
 *
 * ملاحظة: لا يتم إرسال أي صورة شاشة لأي خادم — النص المستخرج فقط عند استخدام المحرك الاحتياطي.
 */
object Translator {

    private const val TAG = "Translator"
    private const val CONNECT_TIMEOUT_MS = 7000
    private const val READ_TIMEOUT_MS = 9000
    private const val MAX_CHARS = 1500
    private const val MLKIT_RETRY_COOLDOWN_MS = 30_000L

    private val clientLock = Any()
    private val translateLock = Any()

    private var mlkitClient: MlKitTranslator? = null
    private var currentPairKey: String = ""
    private var lastModelFailMs: Long = 0L

    @Volatile var modelState: ModelState = ModelState.IDLE
        private set
    @Volatile var modelMessage: String = "نموذج ML Kit غير مهيأ بعد"
        private set

    private val modelListeners = CopyOnWriteArraySet<(ModelState, String) -> Unit>()

    fun addModelStateListener(listener: (ModelState, String) -> Unit) {
        modelListeners.add(listener)
    }

    fun removeModelStateListener(listener: (ModelState, String) -> Unit) {
        modelListeners.remove(listener)
    }

    private fun updateModelState(state: ModelState, message: String) {
        modelState = state
        modelMessage = message
        for (l in modelListeners) {
            try { l(state, message) } catch (_: Exception) {}
        }
    }

    /**
     * بدء تحميل نموذج ML Kit المحلي لزوج اللغات المحدد في الخلفية.
     * يعيد المحاولة تلقائياً بعد انتهاء فترة التهدئة إذا فشل التحميل مؤقتاً (انقطاع شبكة مثلاً).
     */
    fun ensureModel(
        sourceLang: String = TranslatorSettings.sourceLang,
        targetLang: String = TranslatorSettings.targetLang,
        forceRetry: Boolean = false
    ) {
        val pairKey = "${sourceLang.lowercase()}->${targetLang.lowercase()}"
        val client: MlKitTranslator?
        synchronized(clientLock) {
            if (forceRetry) {
                lastModelFailMs = 0L
            }
            if (pairKey == currentPairKey && modelState == ModelState.READY && mlkitClient != null) {
                return
            }
            if (pairKey == currentPairKey && modelState == ModelState.DOWNLOADING) {
                return
            }
            val now = System.currentTimeMillis()
            if (!forceRetry && pairKey == currentPairKey &&
                modelState == ModelState.UNAVAILABLE &&
                now - lastModelFailMs < MLKIT_RETRY_COOLDOWN_MS
            ) {
                return
            }
            client = getOrCreateClientLocked(sourceLang, targetLang)
            if (client == null) return
            updateModelState(ModelState.DOWNLOADING, "جاري تجهيز نموذج الترجمة المحلي ($sourceLang ← $targetLang)...")
        }

        try {
            val conditions = DownloadConditions.Builder().build()
            client!!.downloadModelIfNeeded(conditions)
                .addOnSuccessListener {
                    synchronized(clientLock) {
                        if (currentPairKey == pairKey) {
                            lastModelFailMs = 0L
                            updateModelState(ModelState.READY, "نموذج ML Kit جاهز للعمل دون إنترنت ($sourceLang ← $targetLang)")
                        }
                    }
                    Log.i(TAG, "ML Kit model ready for $pairKey")
                }
                .addOnFailureListener { e ->
                    synchronized(clientLock) {
                        if (currentPairKey == pairKey) {
                            lastModelFailMs = System.currentTimeMillis()
                            updateModelState(
                                ModelState.UNAVAILABLE,
                                "تعذّر تحميل النموذج المحلي (${e.message ?: "خطأ شبكة"}) — سيُستخدم المحرك البديل"
                            )
                        }
                    }
                    Log.w(TAG, "ML Kit model download failed for $pairKey: ${e.message}")
                }
        } catch (e: Exception) {
            synchronized(clientLock) {
                lastModelFailMs = System.currentTimeMillis()
                updateModelState(ModelState.UNAVAILABLE, "خطأ ML Kit: ${e.message ?: "غير معروف"}")
            }
        }
    }

    private fun getOrCreateClientLocked(sourceLang: String, targetLang: String): MlKitTranslator? {
        val srcTag = mapToMlKitLang(sourceLang)
        val dstTag = mapToMlKitLang(targetLang)
        if (srcTag == null || dstTag == null || srcTag == dstTag) {
            updateModelState(ModelState.UNAVAILABLE, "زوج اللغات غير مدعوم في ML Kit المحلي")
            return null
        }
        val pairKey = "${sourceLang.lowercase()}->${targetLang.lowercase()}"
        if (mlkitClient != null && currentPairKey == pairKey) {
            return mlkitClient
        }
        try { mlkitClient?.close() } catch (_: Exception) {}
        mlkitClient = null
        currentPairKey = pairKey
        return try {
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(srcTag)
                .setTargetLanguage(dstTag)
                .build()
            val created = Translation.getClient(options)
            mlkitClient = created
            created
        } catch (e: Exception) {
            lastModelFailMs = System.currentTimeMillis()
            updateModelState(ModelState.UNAVAILABLE, "فشل إنشاء ML Kit: ${e.message}")
            null
        }
    }

    private fun mapToMlKitLang(code: String): String? = when (code.lowercase()) {
        "en" -> TranslateLanguage.ENGLISH
        "ar" -> TranslateLanguage.ARABIC
        "fr" -> TranslateLanguage.FRENCH
        "de" -> TranslateLanguage.GERMAN
        "es" -> TranslateLanguage.SPANISH
        "it" -> TranslateLanguage.ITALIAN
        "pt" -> TranslateLanguage.PORTUGUESE
        "tr" -> TranslateLanguage.TURKISH
        "id" -> TranslateLanguage.INDONESIAN
        "nl" -> TranslateLanguage.DUTCH
        "ru" -> TranslateLanguage.RUSSIAN
        else -> null
    }

    fun close() {
        synchronized(clientLock) {
            try { mlkitClient?.close() } catch (_: Exception) {}
            mlkitClient = null
            currentPairKey = ""
            modelState = ModelState.IDLE
        }
    }

    /**
     * ترجمة النص مع إرجاع اسم المحرك والخطأ الحقيقي إن حدث.
     * يُستدعى من خيط خلفية فقط (IO).
     */
    fun translateDetailed(
        text: String,
        sourceLang: String = TranslatorSettings.sourceLang,
        targetLang: String = TranslatorSettings.targetLang
    ): TranslationResult {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return TranslationResult(null, "None", "نص فارغ")
        if (sourceLang.equals(targetLang, ignoreCase = true)) {
            return TranslationResult(null, "None", "لغة المصدر مطابقة للهدف")
        }
        if (targetLang.equals("ar", ignoreCase = true) && TextDetector.isMostlyArabic(trimmed)) {
            return TranslationResult(null, "None", "النص عربي بالفعل")
        }

        val limited = if (trimmed.length > MAX_CHARS) trimmed.take(MAX_CHARS) else trimmed
        val errors = ArrayList<String>()

        // 1) ML Kit المحلي — فقط إذا كان جاهزاً أو جاري المحاولة
        val pairKey = "${sourceLang.lowercase()}->${targetLang.lowercase()}"
        if (modelState == ModelState.READY && currentPairKey == pairKey) {
            val ml = translateMlKit(limited, sourceLang, targetLang)
            if (!ml.isNullOrBlank() && !isSameMeaninglessEcho(trimmed, ml)) {
                return TranslationResult(ml.trim(), "ML Kit")
            }
            errors.add("ML Kit لم يُرجع ترجمة صالحة")
        } else {
            // شغّل تحميل النموذج في الخلفية ليكون جاهزاً في الترجمات القادمة
            ensureModel(sourceLang, targetLang)
        }

        // 2) Google Translate web endpoint (مجاني ويعطي صياغة عربية طبيعية)
        val googleRes = translateGoogleGtx(limited, sourceLang, targetLang)
        if (googleRes.isSuccess && !isSameMeaninglessEcho(trimmed, googleRes.translatedText!!)) {
            return googleRes
        }
        googleRes.error?.let { errors.add("Google: $it") }

        // 3) MyMemory API (احتياطي ثانٍ مجاني)
        val mmRes = translateMyMemory(limited, sourceLang, targetLang)
        if (mmRes.isSuccess && !isSameMeaninglessEcho(trimmed, mmRes.translatedText!!)) {
            return mmRes
        }
        mmRes.error?.let { errors.add("MyMemory: $it") }

        // 4) إذا لم ينجح المحركان عبر الإنترنت، نحاول ML Kit مرة أخرى إن لم يكن جاهزاً من قبل
        if (modelState != ModelState.READY) {
            val mlRetry = translateMlKit(limited, sourceLang, targetLang)
            if (!mlRetry.isNullOrBlank() && !isSameMeaninglessEcho(trimmed, mlRetry)) {
                return TranslationResult(mlRetry.trim(), "ML Kit")
            }
        }

        val summary = if (errors.isEmpty()) "فشل جميع محركات الترجمة" else errors.joinToString(" | ")
        return TranslationResult(null, "Error", summary)
    }

    /** دالة مختصرة للتوافق مع المستدعي القديم */
    fun translate(text: String): String {
        return translateDetailed(text).translatedText ?: text.trim()
    }

    private fun isSameMeaninglessEcho(src: String, dst: String): Boolean {
        return TextDetector.normalizeKey(src) == TextDetector.normalizeKey(dst)
    }

    private fun translateMlKit(text: String, sourceLang: String, targetLang: String): String? {
        val client = synchronized(clientLock) {
            val pairKey = "${sourceLang.lowercase()}->${targetLang.lowercase()}"
            if (currentPairKey == pairKey && modelState == ModelState.READY) mlkitClient else null
        } ?: return null

        return synchronized(translateLock) {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    withTimeoutOrNull(8000L) {
                        suspendCoroutine<String?> { cont ->
                            client.translate(text)
                                .addOnSuccessListener { cont.resume(it) }
                                .addOnFailureListener { e ->
                                    Log.w(TAG, "ML Kit translate error: ${e.message}")
                                    cont.resume(null)
                                }
                        }
                    }
                }
            }.getOrNull()
        }
    }

    private fun translateGoogleGtx(text: String, sourceLang: String, targetLang: String): TranslationResult {
        var conn: HttpURLConnection? = null
        return try {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val url = URL(
                "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sourceLang&tl=$targetLang&dt=t&q=$encoded"
            )
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Mozilla/5.0")
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code != 200) {
                return TranslationResult(null, "Google", "HTTP $code")
            }
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val parsed = parseGoogleGtx(body)
            if (parsed.isNullOrBlank()) {
                TranslationResult(null, "Google", "رد غير صالح")
            } else {
                TranslationResult(parsed, "Google")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Google gtx failed: ${e.message}")
            TranslationResult(null, "Google", e.message ?: "خطأ شبكة")
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun translateMyMemory(text: String, sourceLang: String, targetLang: String): TranslationResult {
        var conn: HttpURLConnection? = null
        return try {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val url = URL("https://api.mymemory.translated.net/get?q=$encoded&langpair=$sourceLang|$targetLang")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "ScreenTranslatorAndroid/2.1")
            }
            val code = conn.responseCode
            if (code != 200) {
                return TranslationResult(null, "MyMemory", "HTTP $code")
            }
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val parsed = parseMyMemory(body)
            if (parsed.isNullOrBlank()) {
                TranslationResult(null, "MyMemory", "تم رفض الطلب أو تجاوز الحصة المجانية")
            } else {
                TranslationResult(parsed, "MyMemory")
            }
        } catch (e: Exception) {
            Log.w(TAG, "MyMemory failed: ${e.message}")
            TranslationResult(null, "MyMemory", e.message ?: "خطأ شبكة")
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /**
     * تحليل رد Google gtx JSON (قابل للاختبار في JUnit).
     */
    internal fun parseGoogleGtx(body: String): String? {
        return try {
            val root = JSONArray(body)
            val sentences = root.optJSONArray(0) ?: return null
            val sb = StringBuilder()
            for (i in 0 until sentences.length()) {
                val seg = sentences.optJSONArray(i) ?: continue
                val piece = seg.optString(0, "")
                if (piece.isNotEmpty() && piece != "null") {
                    sb.append(piece)
                }
            }
            val out = decodeHtmlEntities(sb.toString()).trim()
            if (out.isBlank()) null else out
        } catch (_: Exception) {
            null
        }
    }

    /**
     * تحليل رد MyMemory JSON مع رفض رسائل التحذير أو الحالات غير 200 (قابل للاختبار في JUnit).
     */
    internal fun parseMyMemory(body: String): String? {
        return try {
            val json = JSONObject(body)
            val status = json.optInt("responseStatus", 0)
            if (status != 200) return null
            val data = json.optJSONObject("responseData") ?: return null
            val raw = data.optString("translatedText", "").trim()
            if (raw.isBlank()) return null
            val upper = raw.uppercase()
            if (upper.startsWith("MYMEMORY WARNING") ||
                upper.contains("INVALID LANGUAGE PAIR") ||
                upper.contains("PLEASE SELECT TWO DISTINCT LANGUAGES") ||
                upper.contains("QUERY LENGTH LIMIT EXCEEDED")
            ) {
                return null
            }
            decodeHtmlEntities(raw).trim().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * فك ترميز HTML entities الشائعة التي تعيدها خدمات الترجمة المجانية.
     */
    internal fun decodeHtmlEntities(input: String): String {
        if (!input.contains('&')) return input
        var s = input
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
        s = Regex("&#x([0-9a-fA-F]+);").replace(s) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
        }
        s = Regex("&#([0-9]+);").replace(s) { m ->
            m.groupValues[1].toIntOrNull(10)?.toChar()?.toString() ?: m.value
        }
        // &amp; في النهاية لتجنب double-unescaping
        return s.replace("&amp;", "&")
    }
}
