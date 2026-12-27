package com.arabgame.translate

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * مدير النوافذ العائمة (إعادة بناء):
 *
 * - كل ترجمة تُعرض بصندوق **مستقر** مرتبط بمعرّف المسار (trackId) — لا تُنشأ
 *   صناديق جديدة في كل دورة OCR، بل يُحدَّث الصندوق الموجود في مكانه.
 * - موضع الصندوق يبقى ثابتاً ما دام النص الأصلي في المكان نفسه.
 * - يتم حساب الموضع والحجم عبر OverlayGeometry (منع التراكب، البقاء داخل الشاشة).
 * - النصوص في أماكن مختلفة → صناديق منفصلة.
 * - إخفاء لحظي (alpha) عند الحاجة لالتقاط إطار نظيف.
 */
object OverlayManager {

    const val SOURCE_OCR = "ocr"
    const val SOURCE_ACC = "acc"

    private data class OverlayEntry(
        val key: String,
        val sourceTag: String,
        val view: TextView,
        var sourceRect: OcrRect,
        var overlayRect: OcrRect,
        var baseHeightPx: Int,
        var text: String
    )

    private val lock = ReentrantLock()
    private var appContext: Context? = null
    private var windowManager: WindowManager? = null
    private val entries = HashMap<String, OverlayEntry>()
    @Volatile private var hiddenForCapture = false

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        windowManager = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        TranslatorSettings.init(ctx)
    }

    private fun density(): Float = appContext?.resources?.displayMetrics?.density ?: 2.5f

    fun realScreenSize(): Pair<Int, Int> {
        val wm = windowManager
        if (wm != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val b = wm.currentWindowMetrics.bounds
                    if (b.width() > 0 && b.height() > 0) return Pair(b.width(), b.height())
                } else {
                    val metrics = android.util.DisplayMetrics()
                    @Suppress("DEPRECATION")
                    wm.defaultDisplay?.getRealMetrics(metrics)
                    if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                        return Pair(metrics.widthPixels, metrics.heightPixels)
                    }
                }
            } catch (_: Exception) {}
        }
        val dm = appContext?.resources?.displayMetrics
        return Pair((dm?.widthPixels ?: 1080).coerceAtLeast(100), (dm?.heightPixels ?: 2340).coerceAtLeast(100))
    }

    /**
     * عرض/تحديث صندوق الترجمة لمسار [trackId]. إذا كان الصندوق موجوداً يُحدَّث
     * في مكانه (لا يُعاد إنشاؤه) — وهذا يمنع الوميض والاهتزاز.
     *
     * [sourceRect] هو مستطيل النص الأصلي؛ يُستخدم لتحديد موضع الصندوق القريب منه.
     */
    fun showOrUpdate(
        trackId: String,
        text: String,
        sourceRect: OcrRect
    ): Boolean {
        if (text.isBlank()) return false
        val ctx = appContext ?: return false
        val wm = windowManager ?: return false

        val (screenW, screenH) = realScreenSize()
        val dens = density()
        val placement = TranslatorSettings.placement

        lock.withLock {
            try {
                val existing = entries[trackId]
                if (existing != null) {
                    // تحديث المحتوى والأسلوب فقط؛ الصندوق يبقى ثابتاً ما دام النص في مكانه
                    styleTextView(existing.view, text, existing.baseHeightPx, dens)
                    val params = existing.view.layoutParams as WindowManager.LayoutParams
                    val box = computeBoxFor(existing, text, sourceRect, dens, screenW, screenH, placement)
                    params.width = box.w
                    params.x = box.x
                    params.y = box.y
                    existing.view.alpha = if (hiddenForCapture) 0f else 1f
                    existing.sourceRect = sourceRect
                    existing.overlayRect = OcrRect(box.x, box.y, box.x + box.w, box.y + box.h)
                    existing.text = text
                    wm.updateViewLayout(existing.view, params)
                    return true
                }

                // إنشاء صندوق جديد (مرة واحدة لكل مسار)
                val tv = TextView(ctx)
                styleTextView(tv, text, sourceRect.height.coerceAtLeast(20), dens)
                tv.maxWidth = (screenW * 0.88f).toInt()
                tv.alpha = if (hiddenForCapture) 0f else 1f

                val box = computeBoxFor(null, text, sourceRect, dens, screenW, screenH, placement)
                val params = buildLayoutParams(box.w, box.x, box.y)
                wm.addView(tv, params)
                val entry = OverlayEntry(
                    key = trackId,
                    sourceTag = SOURCE_OCR,
                    view = tv,
                    sourceRect = sourceRect,
                    overlayRect = OcrRect(box.x, box.y, box.x + box.w, box.y + box.h),
                    baseHeightPx = sourceRect.height.coerceAtLeast(20),
                    text = text
                )
                entries[trackId] = entry
                scheduleActualRectSync(entry)
                return true
            } catch (e: Exception) {
                Log.e("Overlay", "showOrUpdate failed: ${e.message}")
                return false
            }
        }
    }

    private fun computeBoxFor(
        existing: OverlayEntry?,
        text: String,
        sourceRect: OcrRect,
        density: Float,
        screenW: Int,
        screenH: Int,
        placement: OverlayPlacement
    ): OverlayGeometry.Box {
        // صناديق باقي المسارات (لتجنب التراكب)
        val others = lock.withLock {
            entries.values
                .filter { it.key != existing?.key }
                .map { OverlayGeometry.Box(it.overlayRect.left, it.overlayRect.top, it.overlayRect.width, it.overlayRect.height) }
        }
        return OverlayGeometry.computeBox(
            source = sourceRect,
            text = text,
            density = density,
            fontScale = TranslatorSettings.fontScale,
            screenW = screenW,
            screenH = screenH,
            placement = placement,
            existing = others
        )
    }

    /** عرض صندوق بنص محدد عند حدود معينة (يُستخدم من خدمة إمكانية الوصول). */
    fun showAtBounds(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        text: String,
        rawKey: String,
        sourceTag: String = SOURCE_ACC
    ): Boolean {
        val rect = OcrRect(left, top, right, bottom)
        return showOrUpdateAt(rect, text, "$sourceTag::$rawKey", sourceTag)
    }

    private fun showOrUpdateAt(rect: OcrRect, text: String, key: String, sourceTag: String): Boolean {
        if (text.isBlank()) return false
        val ctx = appContext ?: return false
        val wm = windowManager ?: return false
        val (screenW, screenH) = realScreenSize()
        val dens = density()

        lock.withLock {
            try {
                val existing = entries[key]
                if (existing != null) {
                    styleTextView(existing.view, text, existing.baseHeightPx, dens)
                    val params = existing.view.layoutParams as WindowManager.LayoutParams
                    val box = OverlayGeometry.computeBox(
                        source = rect, text = text, density = dens,
                        fontScale = TranslatorSettings.fontScale,
                        screenW = screenW, screenH = screenH,
                        placement = TranslatorSettings.placement,
                        existing = entries.values
                            .filter { it.key != key }
                            .map { OverlayGeometry.Box(it.overlayRect.left, it.overlayRect.top, it.overlayRect.width, it.overlayRect.height) }
                    )
                    params.width = box.w
                    params.x = box.x
                    params.y = box.y
                    existing.overlayRect = OcrRect(box.x, box.y, box.x + box.w, box.y + box.h)
                    existing.text = text
                    wm.updateViewLayout(existing.view, params)
                    return true
                }
                val tv = TextView(ctx)
                styleTextView(tv, text, rect.height.coerceAtLeast(20), dens)
                val box = OverlayGeometry.computeBox(
                    source = rect, text = text, density = dens,
                    fontScale = TranslatorSettings.fontScale,
                    screenW = screenW, screenH = screenH,
                    placement = TranslatorSettings.placement
                )
                val params = buildLayoutParams(box.w, box.x, box.y)
                wm.addView(tv, params)
                entries[key] = OverlayEntry(
                    key = key, sourceTag = sourceTag, view = tv,
                    sourceRect = rect,
                    overlayRect = OcrRect(box.x, box.y, box.x + box.w, box.y + box.h),
                    baseHeightPx = rect.height.coerceAtLeast(20), text = text
                )
                return true
            } catch (e: Exception) {
                Log.e("Overlay", "showAtBounds failed: ${e.message}")
                return false
            }
        }
    }

    private fun scheduleActualRectSync(entry: OverlayEntry) {
        entry.view.post {
            try {
                val w = entry.view.width
                val h = entry.view.height
                if (w > 0 && h > 0) {
                    val loc = IntArray(2)
                    entry.view.getLocationOnScreen(loc)
                    lock.withLock {
                        if (entries[entry.key] === entry) {
                            entry.overlayRect = OcrRect(loc[0], loc[1], loc[0] + w, loc[1] + h)
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun styleTextView(tv: TextView, text: String, baseHeightPx: Int, dens: Float) {
        if (tv.text.toString() != text) tv.text = text
        tv.setTextColor(Color.WHITE)
        val isRtl = TranslatorSettings.isRtlLanguage(TranslatorSettings.targetLang) ||
            TextDetector.isMostlyArabic(text)
        tv.textDirection = if (isRtl) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
        tv.layoutDirection = if (isRtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        tv.gravity = Gravity.CENTER_VERTICAL or if (text.length > 40) {
            if (isRtl) Gravity.RIGHT else Gravity.LEFT
        } else {
            Gravity.CENTER_HORIZONTAL
        }
        tv.setLineSpacing(0f, 1.12f)
        tv.setShadowLayer(2f, 0f, 1f, 0xAA000000.toInt())

        val padH = (7 * dens).toInt()
        val padV = (3 * dens).toInt()
        tv.setPadding(padH, padV, padH, padV)

        val approxLines = maxOf(1, (text.length / 42) + 1)
        val singleLineH = (baseHeightPx.toFloat() / approxLines).coerceAtLeast(16f * dens * 0.65f)
        val baseSp = (singleLineH / dens * 0.85f).coerceIn(11f, 22f)
        val scaledSp = (baseSp * TranslatorSettings.fontScale).coerceIn(10f, 34f)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, scaledSp)
        tv.background = createOverlayBackground(dens, TranslatorSettings.bgOpacity)
    }

    fun createOverlayBackground(dens: Float, opacityPercent: Int): GradientDrawable {
        val alpha = ((opacityPercent.coerceIn(15, 100) / 100f) * 255f).toInt().coerceIn(38, 255)
        val strokeAlpha = (alpha * 0.25f).toInt().coerceIn(15, 90)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f * dens
            setColor(Color.argb(alpha, 12, 16, 22))
            setStroke((1f * dens).toInt().coerceAtLeast(1), Color.argb(strokeAlpha, 255, 255, 255))
        }
    }

    private fun buildLayoutParams(width: Int, x: Int, y: Int): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            flags,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.START
        params.x = x
        params.y = y
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        return params
    }

    /** إعادة تطبيق إعدادات الحجم/الشفافية على الصناديق النشطة (دون إعادة إنشائها). */
    fun applySettingsToActiveOverlays() {
        val dens = density()
        val wm = windowManager ?: return
        lock.withLock {
            for (entry in entries.values) {
                try {
                    styleTextView(entry.view, entry.text, entry.baseHeightPx, dens)
                    wm.updateViewLayout(entry.view, entry.view.layoutParams)
                } catch (_: Exception) {}
            }
        }
    }

    /** إخفاء/إظهار لحظي للنوافذ (alpha) لالتقاط إطار نظيف. */
    fun setHiddenForCapture(hidden: Boolean) {
        hiddenForCapture = hidden
        val targetAlpha = if (hidden) 0f else 1f
        lock.withLock {
            for (entry in entries.values) {
                try {
                    if (entry.view.alpha != targetAlpha) entry.view.alpha = targetAlpha
                } catch (_: Exception) {}
            }
        }
    }

    /** مستطيلات الصناديق النشطة (تُستخدم لتجاهل مناطق النوافذ في كشف تغيّر الإطارات). */
    fun getActiveRects(): List<OcrRect> = lock.withLock {
        val out = ArrayList<OcrRect>(entries.size)
        for (entry in entries.values) out.add(entry.overlayRect)
        out
    }

    fun remove(trackId: String) {
        lock.withLock {
            entries.remove(trackId)?.let { entry ->
                try { windowManager?.removeView(entry.view) } catch (_: Exception) {}
            }
        }
    }

    fun removeBySource(sourceTag: String) {
        lock.withLock {
            val toRemove = entries.values.filter { it.sourceTag == sourceTag }.map { it.key }
            for (k in toRemove) {
                entries.remove(k)?.let { entry ->
                    try { windowManager?.removeView(entry.view) } catch (_: Exception) {}
                }
            }
        }
    }

    fun removeAll() {
        hiddenForCapture = false
        lock.withLock {
            for (entry in entries.values) {
                try { windowManager?.removeView(entry.view) } catch (_: Exception) {}
            }
            entries.clear()
        }
    }

    fun size(): Int = lock.withLock { entries.size }

    fun sizeBySource(sourceTag: String): Int = lock.withLock {
        entries.values.count { it.sourceTag == sourceTag }
    }

    fun clear() = removeAll()
}
