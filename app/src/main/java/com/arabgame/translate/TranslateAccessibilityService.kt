package com.arabgame.translate

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicLong

/**
 * خدمة إمكانية الوصول: تُترجم النصوص في التطبيقات العادية العادية (غير الألعاب).
 *
 * - يأخذ النص من العنصر الرئيسي (focused node) فقط، لا من شجرة كاملة.
 * - يضع النص العربي فوق العنصر مباشرة (نفس حدوده)، وليس كابشن في الأعلى.
 * - يُتخطى النص العربي بالفعل (لا حاجة للترجمة).
 *
 * ملاحظة: الألعاب التي ترسم النصوص مباشرة على الشاشة تُترجم عبر OverlayService (OCR).
 */
class TranslateAccessibilityService : AccessibilityService() {

    private val TAG = "TranslateAcc"
    private var lastSubmitMs = 0L
    private var lastText = ""

    private val MIN_INTERVAL_MS = 700L
    private val MAX_TEXT_LENGTH = 400

    override fun onServiceConnected() {
        super.onServiceConnected()
        try { TranslationCache.init(this) } catch (_: Exception) {}
        try { ArabicOverlayManager.init(this) } catch (_: Exception) {}
        Log.i(TAG, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            if (event == null) return
            val now = System.currentTimeMillis()
            if (now - lastSubmitMs < MIN_INTERVAL_MS) return

            val source = event.source
            if (source == null) return

            // bounds من العنصر نفسه
            val bounds = android.graphics.Rect()
            try { source.getBoundsInScreen(bounds) } catch (_: Exception) {}
            if (bounds.width() < 30 || bounds.height() < 20) return

            // النص من العنصر الرئيسي فقط أولاً
            val focusedText = source.text?.toString()?.trim() ?: ""
            if (focusedText.length < 2 || focusedText.length > MAX_TEXT_LENGTH) return
            if (focusedText == lastText) return
            if (isAlreadyArabic(focusedText)) return

            lastText = focusedText
            lastSubmitMs = now

            // مفتاح ثابت: يضمن تحديث/إزالة النافذة القديمة بدلاً من تراكم النوافذ
            val key = "accessibility_focused"
            translateAndShow(focusedText, bounds, key)
        } catch (e: Exception) {
            Log.e(TAG, "onAccessibilityEvent failed: ${e.message}")
        }
    }

    private fun isAlreadyArabic(text: String): Boolean {
        val arabic = text.count { it.code in 0x0600..0x06FF || it.code in 0x0750..0x077F }
        val total = text.count { it.isLetterOrDigit() }
        return total >= 2 && arabic >= total * 0.6
    }

    private fun translateAndShow(text: String, bounds: android.graphics.Rect, key: String) {
        val cached = try { TranslationCache.get(text) } catch (_: Exception) { null }
        if (cached != null) {
            showOverlay(bounds, cached, key)
            return
        }
        Thread {
            try {
                val translated = kotlinx.coroutines.runBlocking { Translator.translate(text) }
                if (translated.isNotBlank() && translated != text) {
                    try { TranslationCache.put(text, translated) } catch (_: Exception) {}
                    showOverlay(bounds, translated, key)
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun showOverlay(bounds: android.graphics.Rect, text: String, key: String) {
        try {
            Handler(Looper.getMainLooper()).post {
                try {
                    ArabicOverlayManager.showAtBounds(
                        bounds.left, bounds.top, bounds.right, bounds.bottom, text, key
                    )
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    override fun onInterrupt() {}
}
