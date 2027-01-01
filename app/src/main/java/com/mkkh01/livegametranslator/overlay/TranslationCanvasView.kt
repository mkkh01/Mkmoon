package com.mkkh01.livegametranslator.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.view.View
import com.mkkh01.livegametranslator.data.TranslatorSettings
import kotlin.math.max
import kotlin.math.min

/**
 * Transparent canvas that draws the Arabic translation over the original text.
 *
 * Design notes:
 *  - one long-lived view, updated in place: the overlay is never removed/re-added, which is what
 *    prevents flicker;
 *  - drawings are skipped when nothing changed (signature check);
 *  - Arabic shaping and RTL ordering are handled by [StaticLayout] with
 *    [TextDirectionHeuristics.FIRSTSTRONG_RTL];
 *  - the text size shrinks automatically when a translation does not fit its box.
 */
@SuppressLint("ViewConstructor")
class TranslationCanvasView(context: Context) : View(context) {

    data class Label(
        val id: Long,
        val text: String,
        val rect: RectF,
        val originalRect: RectF,
    )

    private var labels: List<Label> = emptyList()
    private var signature: Int = 0

    private var textSizeSp: Float = 18f
    private var textColorArgb: Int = Color.WHITE
    private var backgroundAlpha: Float = 0.72f
    private var coverOriginal: Boolean = false
    private var backgroundColorArgb: Int = 0x0E1116

    private val density = resources.displayMetrics.density
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val coverPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val cornerRadiusPx = 8f * density
    private val horizontalPaddingPx = 10f * density
    private val verticalPaddingPx = 6f * density

    private val layoutCache = LinkedHashMap<Long, CachedLayout>()

    private data class CachedLayout(
        val text: String,
        val widthPx: Int,
        val textSizePx: Float,
        val layout: StaticLayout,
    )

    fun update(
        newLabels: List<Label>,
        settings: TranslatorSettings,
        force: Boolean = false,
    ) {
        val newSignature = computeSignature(newLabels, settings)
        if (!force && newSignature == signature) return
        signature = newSignature
        val deDuplicated = LinkedHashMap<Long, Label>()
        for (label in newLabels) {
            val existing = deDuplicated[label.id]
            if (existing == null) deDuplicated[label.id] = label
        }
        val stableLabels = deDuplicated.values.toList().take(MAX_LABELS)
        labels = stableLabels
        val activeIds = stableLabels.mapTo(HashSet()) { it.id }
        layoutCache.keys.retainAll(activeIds)
        textSizeSp = settings.textSizeSp
        textColorArgb = settings.textColorArgb
        backgroundAlpha = settings.backgroundAlpha
        coverOriginal = settings.coverOriginal
        backgroundColorArgb = settings.backgroundColorArgb()
        invalidate()
    }

    fun clear() {
        if (labels.isEmpty()) return
        labels = emptyList()
        signature = 0
        layoutCache.clear()
        invalidate()
    }

    private fun computeSignature(newLabels: List<Label>, settings: TranslatorSettings): Int {
        var result = 17
        result = 31 * result + settings.textSizeSp.hashCode()
        result = 31 * result + settings.textColorArgb
        result = 31 * result + settings.backgroundAlpha.hashCode()
        result = 31 * result + settings.coverOriginal.hashCode()
        for (label in newLabels) {
            result = 31 * result + label.id.hashCode()
            result = 31 * result + label.text.hashCode()
            result = 31 * result + label.rect.left.toInt()
            result = 31 * result + label.rect.top.toInt()
            result = 31 * result + label.rect.width().toInt()
            result = 31 * result + label.rect.height().toInt()
        }
        return result
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (labels.isEmpty()) return

        for (label in labels) {
            if (coverOriginal) {
                coverPaint.color = colorWithAlpha(backgroundColorArgb, max(0.80f, backgroundAlpha))
                canvas.drawRoundRect(label.originalRect, cornerRadiusPx, cornerRadiusPx, coverPaint)
            }

            backgroundPaint.color = colorWithAlpha(backgroundColorArgb, backgroundAlpha)
            canvas.drawRoundRect(label.rect, cornerRadiusPx, cornerRadiusPx, backgroundPaint)

            val availableWidth = (label.rect.width() - horizontalPaddingPx * 2f).toInt()
            if (availableWidth <= 0) continue
            val availableHeight = label.rect.height() - verticalPaddingPx * 2f

            var sizePx = textSizeSp * density
            var cached = layoutFor(label, availableWidth, sizePx)
            var guard = 0
            while (cached.layout.height > availableHeight && sizePx > MIN_TEXT_SIZE_SP * density && guard < 8) {
                sizePx *= 0.88f
                cached = layoutFor(label, availableWidth, sizePx)
                guard++
            }

            val left = label.rect.left + horizontalPaddingPx
            val top = label.rect.top + max(
                verticalPaddingPx,
                (label.rect.height() - cached.layout.height) / 2f,
            )
            canvas.save()
            canvas.translate(left, top)
            cached.layout.draw(canvas)
            canvas.restore()
        }
    }

    private fun layoutFor(label: Label, widthPx: Int, textSizePx: Float): CachedLayout {
        val key = label.id
        val cached = layoutCache[key]
        if (cached != null &&
            cached.text == label.text &&
            cached.widthPx == widthPx &&
            kotlin.math.abs(cached.textSizePx - textSizePx) < 0.5f
        ) {
            return cached
        }
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColorArgb
            textSize = textSizePx
            isAntiAlias = true
            setShadowLayer(2f * density, 0f, 1f * density, 0xCC000000.toInt())
        }
        val layout = StaticLayout.Builder
            .obtain(label.text, 0, label.text.length, paint, widthPx)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_RTL)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.05f)
            .build()
        val entry = CachedLayout(label.text, widthPx, textSizePx, layout)
        if (layoutCache.size > MAX_CACHED_LAYOUTS) layoutCache.clear()
        layoutCache[key] = entry
        return entry
    }

    private fun colorWithAlpha(rgb: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255).toInt()
        return (a shl 24) or (rgb and 0x00FFFFFF)
    }

    companion object {
        private const val MIN_TEXT_SIZE_SP = 9f
        private const val MAX_CACHED_LAYOUTS = 48
        /** Hard cap: drawing more than this on top of a game is unreadable anyway. */
        private const val MAX_LABELS = 40
    }
}
