package com.arabgame.translate

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * خدمة إمكانية الوصول (Accessibility Service).
 * تلتقط النصوص المعروضة عبر عناصر Android العادية (TextView وغيرها)
 * وتُرسلها إلى TranslationHub لترجمتها وعرضها في النافذة العائمة.
 *
 * ملاحظة: الألعاب التي ترسم النصوص مباشرة على الشاشة (Unity/Unreal)
 * لا تظهر نصوصها هنا، وعندها نعتمد على OCR داخل OverlayService.
 */
class TranslateAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        TranslationCache.init(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val root = event.source ?: return
        val sb = StringBuilder()
        traverse(root, sb)
        val text = sb.toString().trim()
        if (text.isNotEmpty()) {
            TranslationHub.submit(text)
        }
    }

    private fun traverse(node: AccessibilityNodeInfo, out: StringBuilder) {
        val t = node.text
        if (t != null && t.isNotBlank()) {
            out.append(t).append(" ")
        }
        val count = node.childCount
        for (i in 0 until count) {
            node.getChild(i)?.let { traverse(it, out) }
        }
    }

    override fun onInterrupt() {}
}
