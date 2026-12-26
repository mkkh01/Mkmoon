package com.arabgame.translate

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * مدير النوافذ العائمة للترجمة فوق الشاشة.
 *
 * الإصلاحات الرئيسية:
 * - استخدام WindowManager.currentWindowMetrics على Android 11+ (يدعم Samsung A34 والألعاب الأفقية بدقة).
 * - تفعيل LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES + FLAG_LAYOUT_NO_LIMITS لمطابقة إحداثيات MediaProjection 1:1.
 * - تطبيق حجم الخط وشفافية الخلفية وموضع العرض فورياً من TranslatorSettings.
 * - فصل مفاتيح OCR عن مفاتيح Accessibility حتى لا تمسح إحداهما نوافذ الأخرى.
 * - دعم إخفاء لحظي بدون إعادة تخطيط (alpha = 0f) عند الحاجة لالتقاط إطار نظيف خالٍ من النوافذ.
 * - إرجاع المستطيلات النشطة ليتجاهلها FrameDiffDetector.
 */
object ArabicOverlayManager {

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

    /**
     * أبعاد الشاشة الحقيقية (بما في ذلك شريط الحالة ومنطقة الكاميرا) لتطابق MediaProjection 1:1.
     */
    fun realScreenSize(): Pair<Int, Int> {
        val wm = windowManager
        if (wm != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val b = wm.currentWindowMetrics.bounds
                    if (b.width() > 0 && b.height() > 0) {
                        return Pair(b.width(), b.height())
                    }
                } else {
                    val metrics = DisplayMetrics()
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

    fun setBlock(block: OverlayBlock, translatedText: String): Boolean {
        val fullKey = "$SOURCE_OCR::${block.key}"
        return showAt(
            left = block.left,
            top = block.top,
            right = block.right,
            bottom = block.bottom,
            text = translatedText,
            fullKey = fullKey,
            sourceTag = SOURCE_OCR,
            baseHeightPx = block.heightPx
        )
    }

    fun showAtBounds(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        text: String,
        rawKey: String,
        sourceTag: String = SOURCE_ACC
    ): Boolean {
        val fullKey = "$sourceTag::$rawKey"
        return showAt(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            text = text,
            fullKey = fullKey,
            sourceTag = sourceTag,
            baseHeightPx = (bottom - top).coerceAtLeast(20)
        )
    }

    private fun showAt(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        text: String,
        fullKey: String,
        sourceTag: String,
        baseHeightPx: Int
    ): Boolean {
        val ctx = appContext ?: return false
        val wm = windowManager ?: return false
        if (text.isBlank()) return false
        val srcW = (right - left).coerceAtLeast(1)
        val srcH = (bottom - top).coerceAtLeast(1)
        if (srcW < 18 || srcH < 10) return false

        val (screenW, screenH) = realScreenSize()
        val dens = density()
        val placement = TranslatorSettings.placement
        val isRtl = TranslatorSettings.isRtlLanguage(TranslatorSettings.targetLang) ||
            TextDetector.isMostlyArabic(text)

        val minOverlayW = (44 * dens).toInt().coerceAtMost(screenW)
        val maxOverlayW = (screenW * 0.94f).toInt().coerceAtLeast(minOverlayW)
        val desiredW = maxOf(srcW + (12 * dens).toInt(), estimateMinWidthPx(text, dens, maxOverlayW))
            .coerceIn(minOverlayW, maxOverlayW)

        val isShortLabel = text.length <= 24 && !text.contains('\n')
        val maxX = (screenW - desiredW).coerceAtLeast(0)
        val targetX = when {
            isShortLabel -> (((left + right) - desiredW) / 2).coerceIn(0, maxX)
            isRtl -> (right - desiredW + (6 * dens).toInt()).coerceIn(0, maxX)
            else -> (left - (6 * dens).toInt()).coerceIn(0, maxX)
        }

        val targetY = when (placement) {
            OverlayPlacement.OVER -> (top - (3 * dens).toInt()).coerceIn(0, (screenH - srcH).coerceAtLeast(0))
            OverlayPlacement.BELOW -> {
                val belowY = bottom + (4 * dens).toInt()
                if (belowY + (28 * dens).toInt() <= screenH) {
                    belowY
                } else {
                    (top - (34 * dens).toInt()).coerceIn(0, (screenH - 28).coerceAtLeast(0))
                }
            }
        }

        val estimatedH = maxOf(srcH, (30 * dens).toInt())
        val targetRect = OcrRect(targetX, targetY, (targetX + desiredW).coerceAtMost(screenW), (targetY + estimatedH).coerceAtMost(screenH))
        val sourceRect = OcrRect(left, top, right, bottom)

        lock.withLock {
            try {
                val existing = entries[fullKey]
                if (existing != null) {
                    styleTextView(existing.view, text, baseHeightPx, dens, isRtl)
                    val params = existing.view.layoutParams as WindowManager.LayoutParams
                    params.width = desiredW
                    params.x = targetX
                    params.y = targetY
                    existing.view.alpha = if (hiddenForCapture) 0f else 1f
                    existing.sourceRect = sourceRect
                    existing.overlayRect = targetRect
                    existing.baseHeightPx = baseHeightPx
                    existing.text = text
                    wm.updateViewLayout(existing.view, params)
                    scheduleActualRectSync(existing)
                    return true
                }

                val tv = TextView(ctx)
                styleTextView(tv, text, baseHeightPx, dens, isRtl)
                tv.maxWidth = maxOverlayW
                tv.alpha = if (hiddenForCapture) 0f else 1f

                val params = buildLayoutParams(desiredW, targetX, targetY)
                wm.addView(tv, params)
                val entry = OverlayEntry(
                    key = fullKey,
                    sourceTag = sourceTag,
                    view = tv,
                    sourceRect = sourceRect,
                    overlayRect = targetRect,
                    baseHeightPx = baseHeightPx,
                    text = text
                )
                entries[fullKey] = entry
                scheduleActualRectSync(entry)
                return true
            } catch (e: Exception) {
                Log.e("Overlay", "showAt failed: ${e.message}")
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
                    val actual = OcrRect(loc[0], loc[1], loc[0] + w, loc[1] + h)
                    lock.withLock {
                        if (entries[entry.key] === entry) {
                            entry.overlayRect = actual
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun styleTextView(tv: TextView, text: String, baseHeightPx: Int, dens: Float, isRtl: Boolean) {
        if (tv.text.toString() != text) {
            tv.text = text
        }
        tv.setTextColor(Color.WHITE)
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

        // تحجيم الخط بناءً على ارتفاع السطر الأصلي × اختيار المستخدم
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

    private fun estimateMinWidthPx(text: String, dens: Float, maxW: Int): Int {
        // عرض مبدئي معقول للنص العربي حسب حجم الخط
        val approxCharW = 8.2f * dens * TranslatorSettings.fontScale
        val raw = (text.length.coerceAtMost(38) * approxCharW + 18 * dens).toInt()
        return raw.coerceIn((44 * dens).toInt(), maxW)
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

    /**
     * إعادة تنسيق جميع النوافذ الظاهرة فوراً عند تغيير حجم الخط أو الشفافية من الإعدادات.
     */
    fun applySettingsToActiveOverlays() {
        val dens = density()
        val wm = windowManager ?: return
        lock.withLock {
            val isRtl = TranslatorSettings.isRtlLanguage(TranslatorSettings.targetLang)
            for (entry in entries.values) {
                try {
                    val rtl = isRtl || TextDetector.isMostlyArabic(entry.text)
                    styleTextView(entry.view, entry.text, entry.baseHeightPx, dens, rtl)
                    wm.updateViewLayout(entry.view, entry.view.layoutParams)
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * إخفاء/إظهار لحظي للنوافذ باستخدام alpha لتجنب إعادة تخطيط الشاشة عند التقاط إطار OCR نظيف.
     */
    fun setHiddenForCapture(hidden: Boolean) {
        hiddenForCapture = hidden
        val targetAlpha = if (hidden) 0f else 1f
        lock.withLock {
            for (entry in entries.values) {
                try {
                    if (entry.view.alpha != targetAlpha) {
                        entry.view.alpha = targetAlpha
                    }
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * قائمة مستطيلات النوافذ الحالية (المصدر + الترجمة) لاستثنائها من حساب تغيّر الإطارات.
     */
    fun getActiveRects(): List<OcrRect> = lock.withLock {
        val out = ArrayList<OcrRect>(entries.size * 2)
        for (entry in entries.values) {
            out.add(entry.overlayRect)
            out.add(entry.sourceRect)
        }
        out
    }

    /**
     * الاحتفاظ بنوافذ OCR الموجودة في currentRawKeys فقط وإزالة ما اختفى من الشاشة.
     * لا تمسح نوافذ Accessibility.
     */
    fun retainOcr(currentRawKeys: Set<String>) {
        val fullKeep = currentRawKeys.map { "$SOURCE_OCR::$it" }.toHashSet()
        lock.withLock {
            val toRemove = entries.values
                .filter { it.sourceTag == SOURCE_OCR && it.key !in fullKeep }
                .map { it.key }
            for (k in toRemove) {
                entries.remove(k)?.let { entry ->
                    try { windowManager?.removeView(entry.view) } catch (_: Exception) {}
                }
            }
        }
    }

    fun removeBySource(sourceTag: String) {
        lock.withLock {
            val toRemove = entries.values
                .filter { it.sourceTag == sourceTag }
                .map { it.key }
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
