package com.mkkh01.livegametranslator.detection

import com.mkkh01.livegametranslator.core.model.Box

/** Merges overlapping or nearly-touching candidate regions to avoid duplicated OCR work. */
object RegionMerger {

    /** Merges boxes whose gap is at most [maxGapPx] on both axes. */
    fun merge(boxes: List<Box>, maxGapPx: Int): List<Box> {
        if (boxes.size <= 1) return boxes
        val pending = boxes.toMutableList()
        var merged = true
        while (merged) {
            merged = false
            outer@ for (i in pending.indices) {
                for (j in i + 1 until pending.size) {
                    val a = pending[i]
                    val b = pending[j]
                    if (isClose(a, b, maxGapPx)) {
                        val union = a.union(b)
                        pending.removeAt(j)
                        pending[i] = union
                        merged = true
                        break@outer
                    }
                }
            }
        }
        return pending
    }

    fun isClose(a: Box, b: Box, maxGapPx: Int): Boolean {
        val gapX = maxOf(0, maxOf(a.left, b.left) - minOf(a.right, b.right))
        val gapY = maxOf(0, maxOf(a.top, b.top) - minOf(a.bottom, b.bottom))
        return gapX <= maxGapPx && gapY <= maxGapPx
    }
}
