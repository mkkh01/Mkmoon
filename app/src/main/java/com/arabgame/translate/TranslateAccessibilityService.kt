package com.arabgame.translate

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicLong

/**
 * خدمة إمكانية الوصول (Accessibility Service).
 * تلتقط النصوص المعروضة عبر عناصر Android العادية (TextView وغيرها)
 * وتُرسلها إلى TranslationHub لترجمتها وعرضها في النافذة العائمة.
 *
 * ملاحظة: الألعاب التي ترسم النصوص مباشرة على الشاشة (Unity/Unreal)
 * لا تظهر نصوصها هنا، وعندها نعتمد على OCR داخل OverlayService.
 *
 * تتمتع هذه الخدمة بالموثوقية التالية:
 *  - مكرّر محفظ (recycle) لعقد الشجرة لمنع تسرب الذاكرة.
 *  - تكرار بحد أقصى عمقه ومساحة نص مختصرة لتجنب StackOverflowError.
 *  - تهدئة (debounce) لطلبات الترجمة لمنع الانهيار (ANR) عند الأحداث السريعة.
 */
class TranslateAccessibilityService : AccessibilityService() {

    private val TAG = "TranslateAcc"

    // آخر وقت تم فيه إرسال نص
    private val lastSubmitMs = AtomicLong(0L)
    private var lastText = ""

    private val MIN_INTERVAL_MS = 700L
    private val MAX_TEXT_LENGTH = 400
    private val MAX_DEPTH = 40

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            TranslationCache.init(this)
        } catch (e: Exception) {
            Log.e(TAG, "init cache failed: ${e.message}")
        }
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
            if (text.length > MAX_TEXT_LENGTH) return

            lastText = text
            lastSubmitMs.set(now)
            TranslationHub.submit(text)
        } catch (e: Exception) {
            Log.e(TAG, "onAccessibilityEvent failed: ${e.message}")
        }
    }

    private fun collectText(node: AccessibilityNodeInfo, out: StringBuilder, depth: Int) {
        if (depth > MAX_DEPTH) return
        if (out.length >= MAX_TEXT_LENGTH) return

        val text = node.text
        if (text != null && text.isNotBlank()) {
            out.append(text).append(" ")
        }

        var count = 0
        try {
            count = node.childCount
        } catch (e: Exception) {
            return
        }

        val children = ArrayList<AccessibilityNodeInfo>(count)
        for (i in 0 until count) {
            try {
                node.getChild(i)?.let { children.add(it) }
            } catch (e: Exception) {
                // عقد قد لا تكون متاحة
            }
        }

        try {
            for (child in children) {
                if (out.length >= MAX_TEXT_LENGTH) break
                try {
                    collectText(child, out, depth + 1)
                } catch (e: Exception) {
                    // تجاهل عقد محددة
                }
            }
        } finally {
            // إعادة حقن العقد إلزامياً لمنع تسرب الذاكرة (كل عقدة يُعاد حقنها مرة واحدة)
            for (child in children) {
                try { child.recycle() } catch (_: Exception) {}
            }
        }
    }

    override fun onInterrupt() {}
}
