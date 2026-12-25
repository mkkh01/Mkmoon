package com.arabgame.translate

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * كاش للترجمات: يمنع إعادة ترجمة نص سبق ترجمته،
 * ويحفظ الترجمات السابقة بين جلسات التطبيق (SharedPreferences).
 *
 * الكتابة على القرص مجمّعة (batch) وتعمل في خلفية لمنع انسداد الخيط الرئيسي.
 */
object TranslationCache {

    private const val PREFS = "translation_cache"
    private const val MAX = 500

    private val mem = object : LinkedHashMap<String, String>(MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
            size > MAX
    }

    private var prefs: SharedPreferences? = null
    private val writeLock = Any()
    private var pendingWrites = LinkedHashMap<String, String>()
    private var lastFlushMs = 0L
    private var executor: ThreadPoolExecutor? = null
    private val readLock = Any()

    fun init(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        // تحميل ما سبق حفظه في الذاكرة
        p.all.forEach { (k, v) ->
            if (v is String) mem[k] = v
        }
        ensureExecutor(context.applicationContext)
    }

    fun get(key: String): String? = synchronized(readLock) { mem[key] }

    fun put(key: String, value: String) {
        synchronized(readLock) { mem[key] = value }
        synchronized(writeLock) {
            pendingWrites[key] = value
            val now = System.currentTimeMillis()
            if (now - lastFlushMs >= 2000L && pendingWrites.isNotEmpty()) {
                flushLocked(now)
            }
        }
    }

    private fun ensureExecutor(context: Context) {
        if (executor != null) return
        executor = object : ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue(100)
        ) {
            override fun beforeExecute(t: Thread?, r: Runnable?) {
                t?.name = "TranslationCache-Writer"
            }
        }
    }

    private fun flushLocked(now: Long) {
        val p = prefs ?: return
        val copy = HashMap(pendingWrites)
        pendingWrites.clear()
        lastFlushMs = now
        if (copy.isEmpty()) return
        val exec = executor ?: return
        exec.execute {
            try {
                val editor = p.edit()
                copy.forEach { (k, v) -> editor.putString(k, v) }
                editor.apply()
            } catch (_: Exception) {}
        }
    }

    // يجب استدعاؤه من الخيط الرئيسي عند الإنهاء لضمان كتابة ما تبقى
    fun flush() {
        synchronized(writeLock) { flushLocked(System.currentTimeMillis()) }
    }

    fun clear() {
        synchronized(writeLock) {
            mem.clear()
            pendingWrites.clear()
        }
    }
}
