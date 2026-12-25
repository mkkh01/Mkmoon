package com.arabgame.translate

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * مدير النوافذ العائمة للترجمة:
 * - لكل كتلة نصوص تظهر في الشاشة نافذة عربية صغيرة فوق/قرب النص الإنجليزي.
 * - يحافظ على رؤية الترجمة طالما النص موجود، ويلغيها فور اختفائه.
 *
 * يعمل كاملاً على الخيط الرئيسي (WindowManager).
 */
object ArabicOverlayManager {

    private val lock = ReentrantLock()
    private var appContext: Context? = null
    private var windowManager: WindowManager? = null
    private val views = HashMap<String, TextView>()

    fun init(context: Context) {
        appContext = context.applicationContext
        windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    }

    private fun TextView.layoutParams(block: OverlayBlock): WindowManager.LayoutParams {
        val ctx = appContext ?: return WindowManager.LayoutParams()
        val density = ctx.resources.displayMetrics.density
        val padding = (6 * density).toInt()
        val maxW = (ctx.resources.displayMetrics.widthPixels * 0.92).toInt()
        val width = block.widthPx.coerceIn(180, maxW)
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            android.graphics.PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        val x = block.left.coerceIn(0, userScreenWidth() - width)
        params.x = x
        params.y = block.top
        params.width = width
        return params
    }

    private fun userScreenWidth(): Int = appContext?.resources?.displayMetrics?.widthPixels ?: 1080

    fun setBlock(block: OverlayBlock, translatedText: String) {
        val ctx = appContext ?: return
        val wm = windowManager ?: return
        if (translatedText.isBlank()) return

        lock.withLock {
            val existing = views[block.key]
            if (existing != null) {
                // تحديث النص/الموضع فقط
                if (existing.text.toString() != translatedText) {
                    existing.text = translatedText
                }
                try {
                    val params = existing.layoutParams as WindowManager.LayoutParams
                    params.x = block.left.coerceIn(0, userScreenWidth() - params.width)
                    params.y = block.top
                    wm.updateViewLayout(existing, params)
                } catch (_: Exception) {}
                return@withLock
            }
            try {
                val tv = TextView(ctx)
                tv.text = translatedText
                tv.setTextColor(0xFFFFFFFF.toInt())
                tv.setTextDirection(TextView.TEXT_DIRECTION_RTL)
                tv.setTextAlignment(View.TEXT_ALIGNMENT_CENTER)
                tv.setLineSpacing(0f, 1.05f)
                tv.background = ctx.getDrawable(R.drawable.bg_overlay)
                tv.setPadding((10 * ctx.resources.displayMetrics.density).toInt(), (6 * ctx.resources.displayMetrics.density).toInt(), (10 * ctx.resources.displayMetrics.density).toInt(), (6 * ctx.resources.displayMetrics.density).toInt())
                // حجم الخط: تقريبياً عرض كتلة النص الأصلي في واجهة العربية
                val density = ctx.resources.displayMetrics.density
                val fontSp = (block.heightPx / density).coerceIn(13f, 30f)
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSp)
                tv.setMaxWidth((userScreenWidth() * 0.94).toInt())

                val params = tv.layoutParams(block)
                wm.addView(tv, params)
                views[block.key] = tv
            } catch (e: Exception) {
                android.util.Log.e("Overlay", "setBlock failed: ${e.message}")
            }
        }
    }

    /**
     * إلغاء كل النوافذ التي لم تظهر في الفريم الحالي.
     */
    fun retain(currentKeys: Set<String>) {
        lock.withLock {
            val toRemove = views.keys.filter { it !in currentKeys }
            for (k in toRemove) {
                try {
                    windowManager?.removeView(views[k])
                } catch (_: Exception) {}
                views.remove(k)
            }
        }
    }

    fun removeAll() {
        lock.withLock {
            for ((_, view) in views) {
                try { windowManager?.removeView(view) } catch (_: Exception) {}
            }
            views.clear()
        }
    }

    fun size(): Int = views.size

    fun clear() {
        removeAll()
        clearCaption()
    }

    // ---------- Caption overlay (للنصوص غير المرسومة بواسطة Accessibility) ----------

    private var captionView: TextView? = null

    fun setCaption(text: String) {
        val ctx = appContext ?: return
        val wm = windowManager ?: return
        if (text.isBlank()) return
        try {
            if (captionView != null) {
                val existing = captionView!!
                if (existing.text.toString() != text) {
                    existing.text = text
                }
                return
            }
            val density = ctx.resources.displayMetrics.density
            val tv = TextView(ctx)
            tv.text = text
            tv.setTextColor(0xFFFFFFFF.toInt())
            tv.setTextDirection(TextView.TEXT_DIRECTION_RTL)
            tv.setTextAlignment(View.TEXT_ALIGNMENT_CENTER)
            tv.setBackgroundResource(R.drawable.bg_overlay)
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17f)
            tv.setPadding((12 * density).toInt(), (8 * density).toInt(), (12 * density).toInt(), (8 * density).toInt())

            val screenW = ctx.resources.displayMetrics.widthPixels
            val params = WindowManager.LayoutParams(
                (screenW * 0.9).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT
            )
            params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            params.x = 0
            params.y = 0
            wm.addView(tv, params)
            captionView = tv
        } catch (_: Exception) {}
    }

    fun clearCaption() {
        try {
            if (captionView != null) {
                windowManager?.removeView(captionView)
            }
        } catch (_: Exception) {}
        captionView = null
    }
}
