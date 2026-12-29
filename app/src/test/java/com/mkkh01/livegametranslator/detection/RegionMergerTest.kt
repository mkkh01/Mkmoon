package com.mkkh01.livegametranslator.detection

import com.mkkh01.livegametranslator.core.model.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionMergerTest {

    @Test
    fun `overlapping boxes are merged`() {
        val merged = RegionMerger.merge(
            listOf(Box(0, 0, 100, 50), Box(50, 20, 150, 80)),
            maxGapPx = 0,
        )
        assertEquals(1, merged.size)
        assertEquals(Box(0, 0, 150, 80), merged.first())
    }

    @Test
    fun `distant boxes are kept separate`() {
        val merged = RegionMerger.merge(
            listOf(Box(0, 0, 100, 50), Box(400, 400, 500, 450)),
            maxGapPx = 16,
        )
        assertEquals(2, merged.size)
    }

    @Test
    fun `boxes closer than the gap are merged`() {
        val merged = RegionMerger.merge(
            listOf(Box(0, 0, 100, 50), Box(105, 0, 200, 50)),
            maxGapPx = 16,
        )
        assertEquals(1, merged.size)
    }

    @Test
    fun `empty input returns empty output`() {
        assertTrue(RegionMerger.merge(emptyList(), 10).isEmpty())
    }
}
