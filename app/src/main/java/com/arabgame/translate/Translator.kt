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
import java.util.Locale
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
 * - في الوضع الذكي الافتراضي (ONLINE_FIRST):
 *   1) Google Translate `gtx` (يدعم الدفعات Batch — جودة عربية طبيعية وسريعة جداً).
 *   2) MyMemory API (احتياطي مجاني مع تحقق صارم من responseStatus == 200).
 *   3) ML Kit On-Device (احتياطي مجاني دون إنترنت بعد التحميل).
 * - في وضع أوفلاين (OFFLINE_ONLY):
 *   ML Kit On-Device فقط (خصوصية كاملة بدون إرسال نصوص للإنترنت).
 */
object Translator {

    private const val TAG = "Translator"
    private const val CONNECT_TIMEOUT_MS = 6500
    private const val READ_TIMEOUT_MS = 8500
    private const val MAX_CHARS = 1500
    private const val MAX_BATCH_CHARS = 2400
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
     * معالجة النص قبل إرساله للترجمة لتحسين جودة ترجمة كلمات الألعاب:
     * - تحويل النصوص المكتوبة كلها بأحرف كبيرة (ALL CAPS) مثل "PLAY" / "TAP TO START" / "SETTINGS"
     *   إلى صيغة طبيعية ("Play" / "Tap to start" / "Settings") لأن محركات الترجمة تترك ALL-CAPS أحياناً بلا ترجمة.
     * - إزالة الرموز والزخارف الطرفية التي يضيفها OCR من حواف الأزرار.
     */
    internal fun preprocessForTranslation(raw: String): String {
        var s = raw
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        // إزالة رموز زخرفية شائعة حول أزرار الألعاب فقط من البداية/النهاية
        s = s.trim(' ', '•', '·', '|', '►', '▸', '◄', '◂', '»', '«', '›', '‹', '>', '<', '_')
        if (s.isEmpty()) return raw.trim()

        val letters = s.filter { it.isLetter() }
        if (letters.length >= 2 && letters.all { it.isUpperCase() }) {
            val lower = s.lowercase(Locale.ROOT)
            // أول حرف كبير فقط إذا كان أكثر من كلمة أو كلمة واحدة طويلة
            s = if (lower.length == 2 && lower == "ok") {
                "ok"
            } else {
                lower.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                }
            }
        }
        return s
    }

    /**
     * بدء تحميل نموذج ML Kit المحلي لزوج اللغات المحدد في الخلفية.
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
            updateModelState(ModelState.DOWNLOADING, "جاري تجهيز نموذج ML Kit الاحتياطي ($sourceLang ← $targetLang)...")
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
                                "تعذّر تحميل النموذج المحلي (${e.message ?: "خطأ شبكة"})"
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
     * ترجمة دفعة من النصوص دفعة واحدة في طلب HTTP واحد عبر Google gtx لتقليل التأخير وHTTP 429،
     * ثم ترجمة أي عنصر متبقٍ/فاشل بالمسار الفردي (MyMemory → ML Kit).
     */
    fun translateBatch(
        texts: List<String>,
        sourceLang: String = TranslatorSettings.sourceLang,
        targetLang: String = TranslatorSettings.targetLang,
        engineMode: EngineMode = TranslatorSettings.engineMode
    ): Map<String, TranslationResult> {
        if (texts.isEmpty()) return emptyMap()
        val unique = texts.distinct()
        val results = LinkedHashMap<String, TranslationResult>(unique.size)

        if (sourceLang.equals(targetLang, ignoreCase = true)) {
            unique.forEach { results[it] = TranslationResult(null, "None", "لغة المصدر مطابقة للهدف") }
            return results
        }

        val cleanedMap = unique.associateWith { preprocessForTranslation(it) }

        if (engineMode == EngineMode.ONLINE_FIRST) {
            // تقسيم إلى مجموعات بحيث لا يتجاوز طول الطلب الحد الآمن
            val chunks = ArrayList<MutableList<String>>()
            var currentChunk = ArrayList<String>()
            var currentLen = 0
            for (orig in unique) {
                val c = (cleanedMap[orig] ?: orig).take(MAX_CHARS)
                if (c.isBlank()) continue
                if (currentChunk.isNotEmpty() && currentLen + c.length + 1 > MAX_BATCH_CHARS) {
                    chunks.add(currentChunk)
                    currentChunk = ArrayList()
                    currentLen = 0
                }
                currentChunk.add(orig)
                currentLen += c.length + 1
            }
            if (currentChunk.isNotEmpty()) chunks.add(currentChunk)

            for (chunk in chunks) {
                if (chunk.size >= 2) {
                    val prepared = chunk.map { (cleanedMap[it] ?: it).take(MAX_CHARS) }
                    val batchOut = translateGoogleGtxBatch(prepared, sourceLang, targetLang)
                    if (batchOut != null && batchOut.size == chunk.size) {
                        for (i in chunk.indices) {
                            val orig = chunk[i]
                            val cand = batchOut[i].trim()
                            if (cand.isNotBlank() && !isSameMeaninglessEcho(orig, cand)) {
                                results[orig] = TranslationResult(cand, "Google")
                            }
                        }
                    }
                }
            }
        }

        // ترجمة أي عنصر لم يُترجم في الدفعة أو في وضع الأوفلاين
        for (orig in unique) {
            if (results[orig]?.isSuccess == true) continue
            results[orig] = translateDetailed(orig, sourceLang, targetLang, engineMode)
        }
        return results
    }

    /**
     * ترجمة نص واحد مع إرجاع اسم المحرك والخطأ الحقيقي إن حدث.
     */
    fun translateDetailed(
        text: String,
        sourceLang: String = TranslatorSettings.sourceLang,
        targetLang: String = TranslatorSettings.targetLang,
        engineMode: EngineMode = TranslatorSettings.engineMode
    ): TranslationResult {
        val rawTrimmed = text.trim()
        if (rawTrimmed.isBlank()) return TranslationResult(null, "None", "نص فارغ")
        if (sourceLang.equals(targetLang, ignoreCase = true)) {
            return TranslationResult(null, "None", "لغة المصدر مطابقة للهدف")
        }
        if (targetLang.equals("ar", ignoreCase = true) && TextDetector.isMostlyArabic(rawTrimmed)) {
            return TranslationResult(null, "None", "النص عربي بالفعل")
        }

        val cleaned = preprocessForTranslation(rawTrimmed)
        val limited = if (cleaned.length > MAX_CHARS) cleaned.take(MAX_CHARS) else cleaned
        val errors = ArrayList<String>()

        if (engineMode == EngineMode.OFFLINE_ONLY) {
            ensureModel(sourceLang, targetLang)
            val ml = translateMlKit(limited, sourceLang, targetLang)
            if (!ml.isNullOrBlank() && !isSameMeaninglessEcho(rawTrimmed, ml)) {
                return TranslationResult(ml.trim(), "ML Kit")
            }
            return TranslationResult(null, "ML Kit", "نموذج ML Kit غير جاهز أو لم ينتج ترجمة")
        }

        // 1) Google Translate gtx (جودة عربية طبيعية وأفضل للألعاب)
        val googleRes = translateGoogleGtx(limited, sourceLang, targetLang)
        if (googleRes.isSuccess && !isSameMeaninglessEcho(rawTrimmed, googleRes.translatedText!!)) {
            return googleRes
        }
        googleRes.error?.let { errors.add("Google: $it") }

        // 2) MyMemory API (احتياطي مجاني)
        val mmRes = translateMyMemory(limited, sourceLang, targetLang)
        if (mmRes.isSuccess && !isSameMeaninglessEcho(rawTrimmed, mmRes.translatedText!!)) {
            return mmRes
        }
        mmRes.error?.let { errors.add("MyMemory: $it") }

        // 3) ML Kit المحلي (احتياطي بدون إنترنت)
        val pairKey = "${sourceLang.lowercase()}->${targetLang.lowercase()}"
        if (modelState == ModelState.READY && currentPairKey == pairKey) {
            val ml = translateMlKit(limited, sourceLang, targetLang)
            if (!ml.isNullOrBlank() && !isSameMeaninglessEcho(rawTrimmed, ml)) {
                return TranslationResult(ml.trim(), "ML Kit")
            }
            errors.add("ML Kit لم يُرجع ترجمة صالحة")
        } else {
            ensureModel(sourceLang, targetLang)
        }

        // 4) محاولة أخيرة عبر Google gtx بوضع auto إن كان النص بكلمة بلغة أخرى (مثلاً فرنسية في لعبة إنجليزية)
        if (sourceLang != "auto") {
            val autoRes = translateGoogleGtx(limited, "auto", targetLang)
            if (autoRes.isSuccess && !isSameMeaninglessEcho(rawTrimmed, autoRes.translatedText!!)) {
                return TranslationResult(autoRes.translatedText, "Google (Auto)")
            }
        }

        val summary = if (errors.isEmpty()) "لم يُنتج أي محرك ترجمة مختلفة" else errors.joinToString(" | ")
        return TranslationResult(null, "Error", summary)
    }

    fun translate(text: String): String {
        return translateDetailed(text).translatedText ?: text.trim()
    }

    private fun isSameMeaninglessEcho(src: String, dst: String): Boolean {
        val ns = TextDetector.normalizeKey(src)
        val nd = TextDetector.normalizeKey(dst)
        return ns.isEmpty() || nd.isEmpty() || ns == nd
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

    private fun translateGoogleGtxBatch(
        lines: List<String>,
        sourceLang: String,
        targetLang: String
    ): List<String>? {
        val joined = lines.joinToString("\n")
        val res = translateGoogleGtx(joined, sourceLang, targetLang)
        if (!res.isSuccess) return null
        val split = res.translatedText!!.split('\n').map { it.trim() }
        return if (split.size == lines.size) split else null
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
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Accept-Language", "$targetLang,en;q=0.8")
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
                setRequestProperty("User-Agent", "ScreenTranslatorAndroid/2.2")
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
        return s.replace("&amp;", "&")
    }
}
