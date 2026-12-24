package com.arabgame.translate

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * نقطة التقاء بين مصادر النص (Accessibility Service + OCR)
 * وبين واجهة العرض (النافذة العائمة).
 *
 * - يمنع تكرار ترجمة نفس النص (dedupe).
 * - يستخدم الكاش لتجنّب إعادة الترجمة للنصوص السابقة.
 * - يرسل النتيجة إلى الـ listener المسجّل (النافذة العائمة).
 */
object TranslationHub {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var listener: ((String) -> Unit)? = null
    private var lastSource: String = ""

    fun setListener(l: (String) -> Unit) {
        listener = l
    }

    fun submit(sourceText: String) {
        val text = sourceText.trim()
        if (text.isEmpty()) return
        if (text.length > 500) return            // تجاهل النصوص الضخمة/الضوضاء
        if (text == lastSource) return           // منع التكرار الفوري
        lastSource = text

        val cached = TranslationCache.get(text)
        if (cached != null) {
            listener?.invoke(cached)
            return
        }

        scope.launch {
            val translated = Translator.translate(text)
            TranslationCache.put(text, translated)
            listener?.invoke(translated)
        }
    }
}
