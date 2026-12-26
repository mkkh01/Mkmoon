package com.arabgame.translate

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * كاش للترجمات مرتبط بزوج اللغات (source->target):
 * - يمنع إعادة ترجمة نفس النص ويوفر الإنترنت.
 * - يمنع تقديم ترجمة بلغة قديمة عند تغيير اللغة.
 * - يحفظ الترجمات في SharedPreferences عبر خيط كتابة مجمّع (batch) غير حاجز.
 */
object TranslationCache {

    private const val PREFS = "translation_cache_v2"
    private const val MAX = 800

    private val lock = Any()
    private val mem = object : LinkedHashMap<String, String>(MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
            size > MAX
    }

    private var prefs: SharedPreferences? = null
    private val pendingWrites = LinkedHashMap<String, String>()
    private var lastFlushMs = 0L
    private var executor: ThreadPoolExecutor? = null
    @Volatile private var initialized = false

    fun buildKey(sourceLang: String, targetLang: String, rawText: String): String {
        val norm = TextDetector.normalizeKey(rawText)
        return "${sourceLang.lowercase()}->${targetLang.lowercase()}::$norm"
    }

    fun init(context: Context) {
        synchronized(lock) {
            if (initialized && prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs = p
            mem.clear()
            p.all.forEach { (k, v) ->
                if (v is String && v.isNotBlank() && k.contains("::")) {
                    mem[k] = v
                }
            }
            ensureExecutorLocked()
            initialized = true
        }
    }

    fun get(sourceLang: String, targetLang: String, text: String): String? {
        val key = buildKey(sourceLang, targetLang, text)
        return synchronized(lock) { mem[key] }
    }

    fun put(sourceLang: String, targetLang: String, text: String, translated: String) {
        val clean = translated.trim()
        if (clean.isBlank()) return
        val key = buildKey(sourceLang, targetLang, text)
        synchronized(lock) {
            mem[key] = clean
            pendingWrites[key] = clean
            val now = System.currentTimeMillis()
            if (now - lastFlushMs >= 1500L && pendingWrites.isNotEmpty()) {
                flushLocked(now)
            }
        }
    }

    fun size(): Int = synchronized(lock) { mem.size }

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
                    copy.forEach { (k, v) -> editor.putString(k, v) }
                    editor.apply()
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    fun flush() {
        synchronized(lock) { flushLocked(System.currentTimeMillis()) }
    }

    fun clear() {
        synchronized(lock) {
            mem.clear()
            pendingWrites.clear()
            try {
                prefs?.edit()?.clear()?.apply()
            } catch (_: Exception) {}
        }
    }
}
