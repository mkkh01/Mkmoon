package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.Box

/** Briefly cools only regions that produced no accepted OCR text in game mode. */
class RegionScanCooldown(
    private val cooldownMs: Long = 600L,
    private val maxRegions: Int = 64,
) {
    private data class Entry(val box: Box, val untilMs: Long)
    private val entries = ArrayList<Entry>()

    fun eligible(regions: List<Box>, nowMs: Long): List<Box> {
        entries.removeAll { it.untilMs <= nowMs }
        return regions.filterNot { region -> entries.any { related(it.box, region) } }
    }

    fun report(regions: List<Box>, recognized: List<com.mkkh01.livegametranslator.core.model.OcrTextBlock>, nowMs: Long) {
        for (region in regions) {
            val producedText = recognized.any { block -> related(region, block.box) }
            if (producedText) {
                entries.removeAll { related(it.box, region) }
                continue
            }
            entries.removeAll { related(it.box, region) }
            entries.add(Entry(region, nowMs + cooldownMs))
        }
        if (entries.size > maxRegions) {
            entries.sortBy { it.untilMs }
            entries.subList(0, entries.size - maxRegions).clear()
        }
    }

    fun clear() = entries.clear()

    private fun related(a: Box, b: Box): Boolean {
        val intersection = a.intersect(b) ?: return false
        val minArea = minOf(a.area, b.area).coerceAtLeast(1L)
        return intersection.area.toFloat() / minArea >= 0.35f || a.iou(b) >= 0.12f
    }
}
