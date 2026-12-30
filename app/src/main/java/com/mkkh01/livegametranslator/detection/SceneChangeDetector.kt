package com.mkkh01.livegametranslator.detection

import com.mkkh01.livegametranslator.core.model.Box

/**
 * Distinguishes "the screen content changed" from "the same screen was re-read".
 *
 * A page turn, opening another document, zooming in/out and returning to the launcher replace
 * most of the screen at once. At those moments the previous translations are worthless: they must
 * disappear immediately and the new screen must be translated straight away (without waiting for
 * the stability window), otherwise the user sees old Arabic sitting on new English text — the lag
 * that was reported.
 *
 * A text-heavy page, however, must NOT count as a new scene on every scan: the detector compares
 * the covered area of the current frame against the previous frame and only reports a new scene
 * when the covered cells moved apart or the region count jumped. The first frame only seeds the
 * baseline. Stateful on purpose; call [reset] when a session restarts.
 *
 * Pure Kotlin, unit tested.
 */
class SceneChangeDetector {

    companion object {
        private const val GRID = 32
        /** Above this overlap (Jaccard of covered cells) the two frames are the same screen. */
        const val DEFAULT_MATCH_RATIO = 0.55f

        /** More regions appearing/disappearing at once than this also counts as a new scene. */
        const val DEFAULT_REGION_COUNT_DELTA = 4
    }

    private var lastCovered: BooleanArray? = null
    private var lastRegionCount = 0

    /**
     * @return true only when the covered area differs enough from the previous frame.
     */
    fun isNewScene(
        regions: List<Box>,
        frameWidth: Int,
        frameHeight: Int,
        matchRatio: Float = DEFAULT_MATCH_RATIO,
        regionCountDelta: Int = DEFAULT_REGION_COUNT_DELTA,
    ): Boolean {
        if (regions.isEmpty() || frameWidth <= 0 || frameHeight <= 0) return false

        val covered = coverageGrid(regions, frameWidth, frameHeight)
        val previous = lastCovered
        val previousCount = lastRegionCount
        lastCovered = covered
        lastRegionCount = regions.size
        if (previous == null) return false // first frame only seeds the baseline

        var intersection = 0
        var union = 0
        for (i in previous.indices) {
            val a = previous[i]
            val b = covered[i]
            if (a || b) union++
            if (a && b) intersection++
        }
        val overlap = if (union == 0) 1f else intersection.toFloat() / union.toFloat()
        val jump = kotlin.math.abs(regions.size - previousCount)
        return overlap < matchRatio || jump > regionCountDelta
    }

    /** Coverage of the current frame on a coarse grid; overlapping boxes are never counted twice. */
    private fun coverageGrid(regions: List<Box>, frameWidth: Int, frameHeight: Int): BooleanArray {
        val covered = BooleanArray(GRID * GRID)
        for (region in regions) {
            if (region.isEmpty) continue
            val c0 = (region.left.toLong() * GRID / frameWidth).toInt().coerceIn(0, GRID - 1)
            val c1 = (region.right.toLong() * GRID / frameWidth).toInt().coerceIn(0, GRID)
            val r0 = (region.top.toLong() * GRID / frameHeight).toInt().coerceIn(0, GRID - 1)
            val r1 = (region.bottom.toLong() * GRID / frameHeight).toInt().coerceIn(0, GRID)
            for (row in r0 until r1.coerceAtLeast(r0 + 1)) {
                for (col in c0 until c1.coerceAtLeast(c0 + 1)) {
                    covered[row * GRID + col] = true
                }
            }
        }
        return covered
    }

    fun reset() {
        lastCovered = null
        lastRegionCount = 0
    }
}
