package com.mkkh01.livegametranslator.detection

import com.mkkh01.livegametranslator.core.model.Box

/**
 * Distinguishes "something moved" from "the whole scene changed".
 *
 * Page turns, opening another document, zooming in/out and returning to the launcher all replace
 * most of the screen at once. In those moments the previous translations are worthless: they must
 * disappear immediately and the new screen must be translated straight away (without waiting for
 * the stability window), otherwise the user sees the old Arabic sitting on the new English text
 * for a second or two — exactly the lag that was reported.
 *
 * Pure Kotlin, unit tested.
 */
object SceneChangeDetector {

    /** Fraction of the screen that must change to call it a new scene. */
    const val DEFAULT_AREA_RATIO = 0.22f

    /** Many small changes at once are also a new scene (a dense page). */
    const val DEFAULT_MAX_REGIONS = 6

    private const val GRID = 32

    fun isNewScene(
        regions: List<Box>,
        frameWidth: Int,
        frameHeight: Int,
        areaRatio: Float = DEFAULT_AREA_RATIO,
        maxRegions: Int = DEFAULT_MAX_REGIONS,
    ): Boolean {
        if (regions.isEmpty()) return false
        if (regions.size > maxRegions) return true
        if (frameWidth <= 0 || frameHeight <= 0) return false
        // Coverage is measured on a coarse grid: overlapping or duplicate boxes must never be
        // counted twice, otherwise a single redrawn band would look like a page turn.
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
        val ratio = covered.count { it }.toFloat() / (GRID * GRID).toFloat()
        return ratio >= areaRatio
    }
}
