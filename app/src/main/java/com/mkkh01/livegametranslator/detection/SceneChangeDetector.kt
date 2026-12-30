package com.mkkh01.livegametranslator.detection

/**
 * Detects broad, persistent changes in captured pixels. Changed-pixel regions are deliberately
 * not used here: moving sprites and animated HUD elements do not identify a new page or scene.
 *
 * A candidate must differ across most of the image and then remain visually stable in the next
 * analyzed frame. This avoids treating ordinary local motion and animated backgrounds as page
 * transitions. The compact luminance grid keeps the comparison inexpensive.
 */
class SceneChangeDetector {

    private data class Signature(
        val sourceWidth: Int,
        val sourceHeight: Int,
        // Average luminance and local contrast per cell.
        val cells: ByteArray,
    )

    private var baseline: Signature? = null
    private var candidate: Signature? = null

    fun isNewScene(frame: LumaFrame): Boolean {
        if (frame.width <= 0 || frame.height <= 0 || frame.pixels.isEmpty()) return false
        val current = signature(frame)
        val previous = baseline
        if (previous == null) {
            baseline = current
            return false
        }
        if (previous.sourceWidth != current.sourceWidth ||
            previous.sourceHeight != current.sourceHeight
        ) {
            baseline = current
            candidate = null
            return true
        }

        val difference = difference(previous, current)
        if (difference.changedRatio < MIN_CHANGED_RATIO ||
            difference.meanDelta < MIN_MEAN_DELTA
        ) {
            candidate = null
            baseline = current
            return false
        }

        val pending = candidate
        if (pending != null && difference(pending, current).let {
                it.changedRatio <= MAX_CANDIDATE_CHANGED_RATIO &&
                    it.meanDelta <= MAX_CANDIDATE_MEAN_DELTA
            }
        ) {
            baseline = current
            candidate = null
            return true
        }
        candidate = current
        return false
    }

    fun reset() {
        baseline = null
        candidate = null
    }

    private fun signature(frame: LumaFrame): Signature {
        val cells = ByteArray(GRID_SIZE * GRID_SIZE * 2)
        for (cellY in 0 until GRID_SIZE) {
            val top = cellY * frame.height / GRID_SIZE
            val bottom = ((cellY + 1) * frame.height / GRID_SIZE).coerceAtLeast(top + 1)
            for (cellX in 0 until GRID_SIZE) {
                val left = cellX * frame.width / GRID_SIZE
                val right = ((cellX + 1) * frame.width / GRID_SIZE).coerceAtLeast(left + 1)
                var sum = 0
                var sumSquares = 0L
                var count = 0
                for (y in top until minOf(bottom, frame.height)) {
                    for (x in left until minOf(right, frame.width)) {
                        val value = frame.lumaAt(x, y)
                        sum += value
                        sumSquares += value.toLong() * value
                        count++
                    }
                }
                val safeCount = count.coerceAtLeast(1)
                val mean = sum / safeCount
                val variance = (sumSquares / safeCount - mean.toLong() * mean).coerceAtLeast(0L)
                val index = (cellY * GRID_SIZE + cellX) * 2
                cells[index] = mean.toByte()
                cells[index + 1] = kotlin.math.sqrt(variance.toDouble()).toInt().toByte()
            }
        }
        return Signature(frame.sourceWidth, frame.sourceHeight, cells)
    }

    private data class Difference(val changedRatio: Float, val meanDelta: Float)

    private fun difference(a: Signature, b: Signature): Difference {
        var changed = 0
        var totalDelta = 0
        val cellCount = a.cells.size / 2
        for (cell in 0 until cellCount) {
            val index = cell * 2
            val luminanceDelta = kotlin.math.abs(
                (a.cells[index].toInt() and 0xFF) - (b.cells[index].toInt() and 0xFF),
            )
            val contrastDelta = kotlin.math.abs(
                (a.cells[index + 1].toInt() and 0xFF) - (b.cells[index + 1].toInt() and 0xFF),
            )
            val delta = maxOf(luminanceDelta, contrastDelta)
            if (delta >= CELL_DELTA_THRESHOLD) changed++
            totalDelta += delta
        }
        return Difference(
            changedRatio = changed.toFloat() / cellCount,
            meanDelta = totalDelta.toFloat() / cellCount,
        )
    }

    private companion object {
        const val GRID_SIZE = 16
        const val CELL_DELTA_THRESHOLD = 18
        const val MIN_CHANGED_RATIO = 0.62f
        const val MIN_MEAN_DELTA = 28f
        const val MAX_CANDIDATE_CHANGED_RATIO = 0.04f
        const val MAX_CANDIDATE_MEAN_DELTA = 6f
    }
}
