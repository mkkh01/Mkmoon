package com.arabgame.translate

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * خدمة إمكانية الوصول (اختيارية للتطبيقات العادية غير الألعاب).
 *
 * - تتوقف تلقائياً عندما تكون خدمة MediaProjection OCR نشطة حتى لا تتضارب النوافذ.
 * - تستخدم sourceTag منفصل ("acc") ولا تمسح نوافذ OCR.
 * - تنظف AccessibilityNodeInfo بشكل آمن على جميع إصدارات Android.
 */
class TranslateAccessibilityService : AccessibilityService() {

    private val tag = "TranslateAcc"
    private val mainHandler = Handler(Looper.getMainLooper())
    private var scope: CoroutineScope? = null
    private var lastSubmitMs = 0L
    private var lastText = ""

    companion object {
        private const val MIN_INTERVAL_MS = 750L
        private const val MAX_TEXT_LENGTH = 400
        @Volatile var isConnected: Boolean = false
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        TranslatorSettings.init(this)
        TranslationCache.init(this)
        ArabicOverlayManager.init(this)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        isConnected = true
        Log.i(tag, "Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // عند تشغيل MediaProjection OCR نبلغ الخدمة فوراً بأي نقرة أو تغير نافذة لتحديث الترجمة بسرعة
        if (OverlayService.isRunning) {
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            ) {
                OverlayService.notifyScreenInteraction()
            }
            return
        }

        val now = System.currentTimeMillis()
        if (now - lastSubmitMs < MIN_INTERVAL_MS) return

        val source: AccessibilityNodeInfo = event.source ?: return
        try {
            // تجاهل عناصر تطبيقنا نفسه
            val pkg = source.packageName?.toString()
            if (pkg == packageName) return

            val bounds = Rect()
            try { source.getBoundsInScreen(bounds) } catch (_: Exception) { return }
            if (bounds.width() < 24 || bounds.height() < 16) return

            val text = (source.text ?: source.contentDescription)?.toString()?.trim() ?: return
            if (!TextDetector.isRelevantText(text, bounds.width(), bounds.height(), TranslatorSettings.targetLang)) return
            if (text.length > MAX_TEXT_LENGTH) return
            if (text == lastText) return

            lastText = text
            lastSubmitMs = now
            translateAndShow(text, bounds, "acc_focused")
        } catch (e: Exception) {
            Log.e(tag, "onAccessibilityEvent failed: ${e.message}")
        } finally {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                try { source.recycle() } catch (_: Exception) {}
            }
        }
    }

    private fun translateAndShow(text: String, bounds: Rect, key: String) {
        val srcLang = TranslatorSettings.sourceLang
        val dstLang = TranslatorSettings.targetLang
        val cached = TranslationCache.get(srcLang, dstLang, text)
        if (cached != null) {
            showOverlay(bounds, cached, key)
            return
        }
        scope?.launch {
            try {
                val res = Translator.translateDetailed(text, srcLang, dstLang)
                if (res.isSuccess && !OverlayService.isRunning) {
                    val translated = res.translatedText!!
                    TranslationCache.put(srcLang, dstLang, text, translated)
                    TranslatorSettings.recordHistory(text, translated, srcLang, dstLang, res.engine)
                    showOverlay(bounds, translated, key)
                }
            } catch (_: Exception) {}
        }
    }

    private fun showOverlay(bounds: Rect, text: String, key: String) {
        mainHandler.post {
            if (OverlayService.isRunning) return@post
            try {
                ArabicOverlayManager.showAtBounds(
                    left = bounds.left,
                    top = bounds.top,
                    right = bounds.right,
                    bottom = bounds.bottom,
                    text = text,
                    rawKey = key,
                    sourceTag = ArabicOverlayManager.SOURCE_ACC
                )
            } catch (_: Exception) {}
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        isConnected = false
        try { scope?.cancel() } catch (_: Exception) {}
        scope = null
        ArabicOverlayManager.removeBySource(ArabicOverlayManager.SOURCE_ACC)
        super.onDestroy()
    }
}
