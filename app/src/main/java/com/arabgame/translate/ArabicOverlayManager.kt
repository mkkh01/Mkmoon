package com.arabgame.translate

import android.content.Context
import android.graphics.Rect
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * مدير النوافذ العائمة للترجمة العربية فوق النصوص الإنجليزية.
 * - لكل كتلة نص تظهر في الشاشة شاشة عائمة صغيرة فوقها مباشرة، بحجم متناسب.
 * - يزيل الكتل التي لم تعد في الشاشة، مع وضع أمان: إذا فشل كشف النص مؤقتاً لن يتم إزالة النوافذ.
 *
 * يعمل على الخيط الرئيسي (WindowManager).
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

    private fun density(): Float = appContext?.resources?.displayMetrics?.density ?: 2.0f
    private fun screenWidth(): Int = appContext?.resources?.displayMetrics?.widthPixels ?: 1080

    /**
     * إضافة ترجمة فوق كتلة نصوص موجودة فعلاً (من OCR).
     */
    fun setBlock(block: OverlayBlock, translatedText: String): Boolean {
        return showAt(block.left, block.top, block.right, block.bottom, translatedText, block.key,
            widthFallback = block.widthPx, heightFallback = block.heightPx)
    }

    /**
     * إضافة ترجمة فوق حدود محددة (من Accessibility node bounds أو OCR).
     */
    fun showAtBounds(left: Int, top: Int, right: Int, bottom: Int, text: String, key: String): Boolean {
        return showAt(left, top, right, bottom, text, key,
            widthFallback = (right - left).coerceAtLeast(60), heightFallback = (bottom - top).coerceAtLeast(20))
    }

    private fun showAt(left: Int, top: Int, right: Int, bottom: Int, text: String, key: String,
                       widthFallback: Int, heightFallback: Int): Boolean {
        val ctx = appContext ?: return false
        val wm = windowManager ?: return false
        if (text.isBlank()) return false
        if (widthFallback < 40) return false

        lock.withLock {
            try {
                val existing = views[key]
                if (existing != null) {
                    // تحديث النص/الموقع فقط
                    if (existing.text.toString() != text) {
                        existing.text = text
                    }
                    try {
                        val params = existing.layoutParams as WindowManager.LayoutParams
                        val newW = (right - left).coerceIn(180, (screenWidth() * 0.94).toInt())
                        params.width = newW
                        params.x = left.coerceIn(0, userScreenWidth() - params.width)
                        params.y = top
                        wm.updateViewLayout(existing, params)
                    } catch (_: Exception) {}
                    return true
                }

                val density = density()
                val tv = TextView(ctx)
                tv.text = text
                tv.setTextColor(0xFFFFFFFF.toInt())
                tv.setTextDirection(TextView.TEXT_DIRECTION_RTL)
                tv.setTextAlignment(View.TEXT_ALIGNMENT_CENTER)
                tv.setLineSpacing(0f, 1.08f)
                tv.setBackgroundResource(R.drawable.bg_overlay)
                tv.setPadding((8 * density).toInt(), (5 * density).toInt(), (8 * density).toInt(), (5 * density).toInt())

                val fontSp = (heightFallback / density).coerceIn(13f, 30f)
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSp)
                tv.setMaxWidth((userScreenWidth() * 0.94).toInt())

                val maxW = (screenWidth() * 0.92).toInt()
                val width = (right - left).coerceIn(180, maxW)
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
                params.x = left.coerceIn(0, userScreenWidth() - params.width)
                params.y = top
                wm.addView(tv, params)
                views[key] = tv
                return true
            } catch (e: Exception) {
                Log.e("Overlay", "showAt failed: ${e.message}")
                return false
            }
        }
    }

    private fun userScreenWidth(): Int = screenWidth()

    /**
     * إزالة النوافذ التي لم تعد في الفريم الحالي.
     * وضع أمان: إذا لم تُكتشف كتل جديدة (الفريم فشل) لا يتم إزالة أي نافذة.
     */
    fun retain(currentKeys: Set<String>) {
        if (currentKeys.isEmpty()) return  // OCR failed/empty → keep old overlays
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

    fun clear() = removeAll()
}
