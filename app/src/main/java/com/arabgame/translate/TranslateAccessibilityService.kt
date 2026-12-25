package com.arabgame.translate

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicLong

/**
 * خدمة إمكانية الوصول (Accessibility Service).
 * تلتقط النصوص المعروضة عبر عناصر Android العادية (TextView وغيرها)
 * وتُرسلها للترجمة وعرضها في شعار علوي صغير (Caption).
 *
 * ملاحظة: الألعاب التي ترسم النصوص مباشرة على الشاشة (Unity/Unreal)
 * لا تظهر نصوصها هنا، وعندها نعتمد على OCR داخل OverlayService.
 */
class TranslateAccessibilityService : AccessibilityService() {

    private val TAG = "TranslateAcc"
    private val lastSubmitMs = AtomicLong(0L)
    private var lastText = ""

    private val MIN_INTERVAL_MS = 1000L
    private val MAX_TEXT = 350
    private val MAX_DEPTH = 40

    override fun onServiceConnected() {
        super.onServiceConnected()
        try { TranslationCache.init(this) } catch (_: Exception) {}
        try { ArabicOverlayManager.init(this) } catch (_: Exception) {}
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            if (event == null) return
            val now = System.currentTimeMillis()
            if (now - lastSubmitMs.get() < MIN_INTERVAL_MS) return

            val sb = StringBuilder()
            val root = event.source ?: return
            collectText(root, sb, 0)

            val text = sb.toString().trim()
            if (text.isEmpty()) return
            if (text == lastText) return
            if (text.length > MAX_TEXT) return

            lastText = text
            lastSubmitMs.set(now)
            translateAndShow(text)
        } catch (e: Exception) {
            Log.e(TAG, "onAccessibilityEvent failed: ${e.message}")
        }
    }

    private fun collectText(node: AccessibilityNodeInfo, out: StringBuilder, depth: Int) {
        if (depth > MAX_DEPTH) return
        if (out.length >= MAX_TEXT) return
        val text = node.text
        if (text != null && text.isNotBlank()) {
            out.append(text).append(" ")
        }
        val children = ArrayList<AccessibilityNodeInfo>()
        try {
            val count = node.childCount
            for (i in 0 until count) {
                try { node.getChild(i)?.let { children.add(it) } } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        try {
            for (child in children) {
                if (out.length >= MAX_TEXT) break
                try { collectText(child, out, depth + 1) } catch (_: Exception) {}
            }
        } finally {
            for (child in children) {
                try { child.recycle() } catch (_: Exception) {}
            }
        }
    }

    private fun translateAndShow(text: String) {
        val cached = try { TranslationCache.get(text) } catch (_: Exception) { null }
        if (cached != null) {
            showCaption(cached)
            return
        }
        Thread {
            try {
                val translated = kotlinx.coroutines.runBlocking { Translator.translate(text) }
                if (translated.isNotBlank() && translated != text) {
                    try { TranslationCache.put(text, translated) } catch (_: Exception) {}
                    showCaption(translated)
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun showCaption(text: String) {
        try {
            Handler(Looper.getMainLooper()).post {
                try { ArabicOverlayManager.setCaption(text) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    override fun onInterrupt() {}
}
