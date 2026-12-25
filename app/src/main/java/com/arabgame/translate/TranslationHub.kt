package com.arabgame.translate

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * نقطة التقاء بين مصادر النص (Accessibility Service + OCR)
 * وبين واجهة العرض (النافذة العائمة).
 *
 * - يمنع تكرار ترجمة نفس النص (dedupe) مع تهدئة (debounce).
 * - يستخدم الكاش لتجنّب إعادة الترجمة للنصوص السابقة.
 * - يرسل النتيجة إلى الـ listener المسجّل (النافذة العائمة).
 */
object TranslationHub {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val listenerLock = Any()
    private var listener: ((String) -> Unit)? = null
    private var lastSource = ""
    private var lastSubmitMs = 0L

    private const val MIN_INTERVAL_MS = 400L
    private const val MAX_TEXT = 500

    fun setListener(l: (String) -> Unit) {
        synchronized(listenerLock) { listener = l }
    }

    fun clearListener() {
        synchronized(listenerLock) { listener = null }
    }

    fun submit(sourceText: String) {
        val text = sourceText.trim()
        if (text.isEmpty()) return
        if (text.length > MAX_TEXT) return

        val now = System.currentTimeMillis()
        synchronized(listenerLock) {
            if (text == lastSource && now - lastSubmitMs < MIN_INTERVAL_MS) return
            lastSource = text
            lastSubmitMs = now
        }

        val cached = TranslationCache.get(text)
        if (cached != null) {
            safeInvoke(cached)
            return
        }

        scope.launch {
            try {
                val translated = Translator.translate(text)
                TranslationCache.put(text, translated)
                safeInvoke(translated)
            } catch (_: Exception) {
                // تجاهل
            }
        }
    }

    private fun safeInvoke(text: String) {
        try {
            val l = synchronized(listenerLock) { listener }
            if (text.isNotBlank() && l != null) l(text)
        } catch (_: Exception) {}
    }
}
