package com.arabgame.translate

import kotlin.math.abs

enum class FrameChangeKind {
    /** لم يتغير المحتوى خارج مناطق الترجمة */
    UNCHANGED,
    /** تغير جزئي (مثل ظهور/تغير حوار أو زر) */
    PARTIAL_CHANGE,
    /** تغير كبير في المشهد (قائمة جديدة / انتقال شاشة) */
    SCENE_CHANGE
}

data class FrameSignature(
    val width: Int,
    val height: Int,
    val gridCols: Int,
    val gridRows: Int,
    val pixels: IntArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FrameSignature) return false
        return width == other.width && height == other.height &&
            gridCols == other.gridCols && gridRows == other.gridRows &&
            pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + pixels.contentHashCode()
        return result
    }
}

data class FrameDiffResult(
    val kind: FrameChangeKind,
    val changedRatio: Float,
    val meanDelta: Float,
    val comparedCells: Int
)

/**
 * كاشف تغيّرات الإطارات بدون الاعتماد على Android SDK (سهل الاختبار بـ JUnit).
 *
 * يتجاهل النقاط الواقعة داخل مستطيلات النوافذ العائمة (Overlay) حتى لا يسبب
 * عرض الترجمة العربية حلقة لا نهائية من إعادة التقاط الشاشة وOCR.
 */
object FrameDiffDetector {

    const val DEFAULT_COLS = 24
    const val DEFAULT_ROWS = 14
    private const val CELL_DELTA_THRESHOLD = 18
    private const val PARTIAL_CHANGE_RATIO = 0.04f
    private const val SCENE_CHANGE_RATIO = 0.28f

    fun sampleSignature(
        width: Int,
        height: Int,
        cols: Int = DEFAULT_COLS,
        rows: Int = DEFAULT_ROWS,
        pixelProvider: (x: Int, y: Int) -> Int
    ): FrameSignature {
        val safeCols = cols.coerceAtLeast(1)
        val safeRows = rows.coerceAtLeast(1)
        val out = IntArray(safeCols * safeRows)
        if (width <= 0 || height <= 0) {
            return FrameSignature(0, 0, safeCols, safeRows, out)
        }
        var idx = 0
        for (r in 0 until safeRows) {
            val y = ((r + 0.5f) * height / safeRows).toInt().coerceIn(0, height - 1)
            for (c in 0 until safeCols) {
                val x = ((c + 0.5f) * width / safeCols).toInt().coerceIn(0, width - 1)
                out[idx++] = pixelProvider(x, y)
            }
        }
        return FrameSignature(width, height, safeCols, safeRows, out)
    }

    fun compare(
        previous: FrameSignature?,
        current: FrameSignature,
        maskedRects: List<OcrRect> = emptyList()
    ): FrameDiffResult {
        if (previous == null ||
            previous.width != current.width ||
            previous.height != current.height ||
            previous.gridCols != current.gridCols ||
            previous.gridRows != current.gridRows ||
            previous.pixels.size != current.pixels.size
        ) {
            return FrameDiffResult(FrameChangeKind.SCENE_CHANGE, 1.0f, 255f, current.pixels.size)
        }

        val w = current.width
        val h = current.height
        val cols = current.gridCols
        val rows = current.gridRows
        var compared = 0
        var changed = 0
        var totalDelta = 0L

        for (r in 0 until rows) {
            val y = ((r + 0.5f) * h / rows).toInt().coerceIn(0, h - 1)
            for (c in 0 until cols) {
                val x = ((c + 0.5f) * w / cols).toInt().coerceIn(0, w - 1)
                if (isMasked(x, y, maskedRects)) continue
                val idx = r * cols + c
                val delta = colorDelta(previous.pixels[idx], current.pixels[idx])
                compared++
                totalDelta += delta
                if (delta >= CELL_DELTA_THRESHOLD) {
                    changed++
                }
            }
        }

        if (compared == 0) {
            // الشاشة مغطاة بالكامل بنوافذ عائمة (نادر جداً)
            return FrameDiffResult(FrameChangeKind.UNCHANGED, 0f, 0f, 0)
        }

        val ratio = changed.toFloat() / compared.toFloat()
        val mean = totalDelta.toFloat() / compared.toFloat()
        val kind = when {
            ratio >= SCENE_CHANGE_RATIO -> FrameChangeKind.SCENE_CHANGE
            ratio >= PARTIAL_CHANGE_RATIO || mean >= 12f -> FrameChangeKind.PARTIAL_CHANGE
            else -> FrameChangeKind.UNCHANGED
        }
        return FrameDiffResult(kind, ratio, mean, compared)
    }

    private fun isMasked(x: Int, y: Int, rects: List<OcrRect>): Boolean {
        if (rects.isEmpty()) return false
        for (rect in rects) {
            // هامش بسيط (6px) حول النافذة لتجنب تغيرات حواف الظل/الشفافية
            if (x >= rect.left - 6 && x <= rect.right + 6 &&
                y >= rect.top - 6 && y <= rect.bottom + 6
            ) {
                return true
            }
        }
        return false
    }

    internal fun colorDelta(argbA: Int, argbB: Int): Int {
        val dr = abs(((argbA ushr 16) and 0xFF) - ((argbB ushr 16) and 0xFF))
        val dg = abs(((argbA ushr 8) and 0xFF) - ((argbB ushr 8) and 0xFF))
        val db = abs((argbA and 0xFF) - (argbB and 0xFF))
        return (dr + dg + db) / 3
    }
}
