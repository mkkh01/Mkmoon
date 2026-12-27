package com.arabgame.translate

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * مدير كاش الترجمات (إعادة بناء كاملة):
 *
 * - يخزن **النصوص الصحيحة فقط** (يتم فحص النص المصدر قبل التخزين).
 * - مفتاح الكاش: زوج اللغات + نص مطبّع (يمنع خلط اللغات وتجميع الترجمات الخاطئة).
 * - TTL لانتهاء صلاحية البيانات ( default 7 أيام).
 * - LRU لتحديد الحجم (ذاكرة + تخزين دائم).
 * - تنظيف تلقائي للبيانات القديمة (عند التهيئة ودوريًا).
 * - يمنع التكرار غير الضروري (المفتاح فريد بطبيعته).
 *
 * الكاش وسيلة لتسريع الترجمة، وليس مصدرًا لمشاكل الترجمة القديمة.
 */
object TranslationCacheManager {

    private const val PREFS = "translation_cache_v3"
    private const val MAX_MEMORY = 500
    private const val MAX_PERSISTED = 300

    /** مدة صلاحية الدخول بالملي ثانية (7 أيام). */
    const val TTL_MS: Long = 7L * 24 * 60 * 60 * 1000

    private const val KEY_PREFIX = "cache::"

    private class Entry(val value: String, val timestampMs: Long)

    private val lock = Any()
    // LRU: الدخول الأقدم (غير المستخدم) يُزال أولاً عند تجاوز الحد.
    private val mem = object : LinkedHashMap<String, Entry>(MAX_MEMORY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>): Boolean =
            size > MAX_MEMORY
    }

    private var prefs: SharedPreferences? = null
    private val pendingWrites = LinkedHashMap<String, Entry>()
    private var lastFlushMs = 0L
    private var executor: ThreadPoolExecutor? = null
    @Volatile private var initialized = false

    fun buildKey(sourceLang: String, targetLang: String, rawText: String): String {
        val norm = TextDetector.normalizeKey(rawText)
        return "${sourceLang.lowercase()}->${targetLang.lowercase()}::$norm"
    }

    /**
     * تهيئة الكاش. يقبل [context] nullable لتسهيل الاختبار (ذاكرة فقط دون تخزين دائم).
     */
    fun init(context: Context?) {
        synchronized(lock) {
            if (initialized) return
            if (context != null) {
                prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            }
            loadFromPrefsLocked()
            ensureExecutorLocked()
            initialized = true
        }
    }

    private fun loadFromPrefsLocked() {
        mem.clear()
        val p = prefs ?: return
        try {
            for ((k, v) in p.all) {
                if (!k.startsWith(KEY_PREFIX)) continue
                if (v !is String) continue
                val entry = parseEntry(v) ?: continue
                val now = System.currentTimeMillis()
                if (now - entry.timestampMs > TTL_MS) continue // تنظيف البيانات القديمة عند التهيئة
                mem[k.removePrefix(KEY_PREFIX)] = entry
            }
        } catch (_: Exception) {}
    }

    private fun parseEntry(raw: String): Entry? {
        return try {
            val obj = JSONObject(raw)
            Entry(obj.optString("v", ""), obj.optLong("t", 0L))
        } catch (_: Exception) {
            null
        }
    }

    fun get(sourceLang: String, targetLang: String, text: String): String? {
        val key = buildKey(sourceLang, targetLang, text)
        return synchronized(lock) {
            val entry = mem[key] ?: return null
            if (isExpired(entry)) {
                mem.remove(key)
                return null
            }
            entry.value
        }
    }

    /**
     * حفظ ترجمة في الكاش **إذا كان النص المصدر صحيحاً** (لا يُخزّن نتائج OCR غير الصحيحة).
     * يعيد true إذا تم التخزين، false إذا تم رفض النص أو الترجمة.
     */
    fun put(sourceLang: String, targetLang: String, text: String, translated: String): Boolean {
        val cleanTranslated = translated.trim()
        if (cleanTranslated.isBlank()) return false
        // تخزين النصوص الصحيحة فقط
        if (!TextFilteringEngine.isCacheableSourceText(text, targetLang)) return false

        val key = buildKey(sourceLang, targetLang, text)
        synchronized(lock) {
            mem[key] = Entry(cleanTranslated, System.currentTimeMillis())
            pendingWrites[key] = mem[key]!!
            val now = System.currentTimeMillis()
            if (now - lastFlushMs >= 1500L && pendingWrites.isNotEmpty()) {
                flushLocked(now)
            }
        }
        return true
    }

    fun size(): Int = synchronized(lock) { mem.size }

    fun clear() {
        synchronized(lock) {
            mem.clear()
            pendingWrites.clear()
            try {
                prefs?.edit()?.clear()?.apply()
            } catch (_: Exception) {}
        }
    }

    /** تنظيف تلقائي للبيانات المنتهية الصلاحية (ينفَّذ دورياً). */
    fun cleanupExpired(now: Long = System.currentTimeMillis()): Int {
        synchronized(lock) {
            val toRemove = mem.filterValues { now - it.timestampMs > TTL_MS }.keys
            toRemove.forEach { mem.remove(it) }
            return toRemove.size
        }
    }

    fun flush() {
        synchronized(lock) { flushLocked(System.currentTimeMillis()) }
    }

    private fun isExpired(entry: Entry): Boolean =
        System.currentTimeMillis() - entry.timestampMs > TTL_MS

    private fun ensureExecutorLocked() {
        if (executor != null) return
        executor = object : ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(200),
            ThreadPoolExecutor.DiscardOldestPolicy()
        ) {
            override fun beforeExecute(t: Thread?, r: Runnable?) {
                t?.name = "TranslationCache-Writer"
            }
        }
    }

    private fun flushLocked(now: Long) {
        val p = prefs ?: return
        if (pendingWrites.isEmpty()) return
        val copy = HashMap(pendingWrites)
        pendingWrites.clear()
        lastFlushMs = now
        val exec = executor ?: return
        try {
            exec.execute {
                try {
                    val editor = p.edit()
                    // الحفاظ على الحد الأقصى للتخزين الدائم
                    val toStore = copy.entries.sortedBy { it.value.timestampMs }.take(MAX_PERSISTED)
                    toStore.forEach { (k, e) ->
                        editor.putString(
                            KEY_PREFIX + k,
                            JSONObject().put("v", e.value).put("t", e.timestampMs).toString()
                        )
                    }
                    editor.apply()
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }
}
