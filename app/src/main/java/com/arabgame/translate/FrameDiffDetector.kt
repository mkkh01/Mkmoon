package com.arabgame.translate

import kotlin.math.abs

enum class FrameChangeKind {
    /** لم يتغير المحتوى */
    UNCHANGED,
    /** تغير جزئي (حوار جديد / زر تغيّر / انتقال قائمة) */
    PARTIAL_CHANGE,
    /** تغير كبير في المشهد */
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
 * كاشف تغيّرات الإطارات (مستقل عن Android SDK لسهولة الاختبار بـ JUnit).
 *
 * - يقارن الإطار الحالي بآخر إطار «مرجعي نظيف» (أو إطار خالٍ من تغيّرات النوافذ).
 * - يدعم حساسية عالية خارج مناطق الترجمة لالتقاط ضغطات الشاشة وتبدّل الحوارات فوراً.
 * - يلتقط أيضاً التغير الواضح داخل مناطق الترجمة الشفافة (في حال تغير النص في نفس المربع).
 */
object FrameDiffDetector {

    const val DEFAULT_COLS = 32
    const val DEFAULT_ROWS = 18

    private const val CELL_DELTA_THRESHOLD = 11
    private const val INSIDE_MASK_DELTA_THRESHOLD = 8
    private const val PARTIAL_CHANGE_RATIO = 0.012f
    private const val SCENE_CHANGE_RATIO = 0.22f
    private const val INSIDE_CHANGE_RATIO = 0.16f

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
        maskedRects: List<OcrRect> = emptyList(),
        detectInsideMaskChange: Boolean = false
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
        var comparedOutside = 0
        var changedOutside = 0
        var totalDeltaOutside = 0L

        var comparedInside = 0
        var changedInside = 0

        for (r in 0 until rows) {
            val y = ((r + 0.5f) * h / rows).toInt().coerceIn(0, h - 1)
            for (c in 0 until cols) {
                val x = ((c + 0.5f) * w / cols).toInt().coerceIn(0, w - 1)
                val idx = r * cols + c
                val delta = colorDelta(previous.pixels[idx], current.pixels[idx])
                if (isMasked(x, y, maskedRects)) {
                    if (detectInsideMaskChange) {
                        comparedInside++
                        if (delta >= INSIDE_MASK_DELTA_THRESHOLD) {
                            changedInside++
                        }
                    }
                    continue
                }
                comparedOutside++
                totalDeltaOutside += delta
                if (delta >= CELL_DELTA_THRESHOLD) {
                    changedOutside++
                }
            }
        }

        val outsideRatio = if (comparedOutside > 0) changedOutside.toFloat() / comparedOutside else 0f
        val outsideMean = if (comparedOutside > 0) totalDeltaOutside.toFloat() / comparedOutside else 0f
        val insideRatio = if (comparedInside > 0) changedInside.toFloat() / comparedInside else 0f

        val kind = when {
            outsideRatio >= SCENE_CHANGE_RATIO -> FrameChangeKind.SCENE_CHANGE
            outsideRatio >= PARTIAL_CHANGE_RATIO || outsideMean >= 6.5f -> FrameChangeKind.PARTIAL_CHANGE
            detectInsideMaskChange && comparedInside >= 2 && insideRatio >= INSIDE_CHANGE_RATIO ->
                FrameChangeKind.PARTIAL_CHANGE
            else -> FrameChangeKind.UNCHANGED
        }
        return FrameDiffResult(kind, maxOf(outsideRatio, insideRatio), outsideMean, comparedOutside)
    }

    private fun isMasked(x: Int, y: Int, rects: List<OcrRect>): Boolean {
        if (rects.isEmpty()) return false
        for (rect in rects) {
            // هامش بسيط (10px) حول النافذة لتجنب تغيرات حواف الظل أو الخطوط المضادة للتعرج
            if (x >= rect.left - 10 && x <= rect.right + 10 &&
                y >= rect.top - 10 && y <= rect.bottom + 10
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
