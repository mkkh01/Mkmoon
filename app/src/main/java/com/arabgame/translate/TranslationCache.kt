package com.arabgame.translate

import android.content.Context
import android.content.SharedPreferences

/**
 * كاش للترجمات: يمنع إعادة ترجمة نص سبق ترجمته،
 * ويحفظ الترجمات السابقة بين جلسات التطبيق (SharedPreferences).
 */
object TranslationCache {

    private const val PREFS = "translation_cache"
    private const val MAX = 500

    // LRU بسيط في الذاكرة للسرعة
    private val mem = object : LinkedHashMap<String, String>(MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
            size > MAX
    }

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // تحميل ما سبق حفظه في الذاكرة
        prefs.all.forEach { (k, v) ->
            if (v is String) mem[k] = v
        }
    }

    fun get(key: String): String? = mem[key]

    fun put(key: String, value: String) {
        mem[key] = value
        prefs.edit().putString(key, value).apply()
    }
}
