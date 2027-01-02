package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import org.junit.Assert.assertEquals
import org.junit.Test

class RegionScanCooldownTest {
    @Test
    fun `failed OCR cools only that region and new region remains eligible`() {
        val cooldown = RegionScanCooldown(cooldownMs = 600)
        val failed = Box(100, 100, 300, 200)
        val dialogue = Box(600, 700, 900, 800)
        cooldown.report(listOf(failed), recognized = emptyList(), nowMs = 1_000)
        assertEquals(listOf(dialogue), cooldown.eligible(listOf(failed, dialogue), nowMs = 1_100))
    }

    @Test
    fun `failed region becomes eligible again after its brief cooldown`() {
        val cooldown = RegionScanCooldown(cooldownMs = 600)
        val box = Box(100, 100, 300, 200)
        cooldown.report(listOf(box), recognized = emptyList(), nowMs = 1_000)
        assertEquals(listOf(box), cooldown.eligible(listOf(box), nowMs = 1_600))
    }

    @Test
    fun `successful OCR clears only the matching region cooldown`() {
        val cooldown = RegionScanCooldown(cooldownMs = 600)
        val first = Box(100, 100, 300, 200)
        val second = Box(600, 700, 900, 800)
        cooldown.report(listOf(first, second), recognized = emptyList(), nowMs = 1_000)
        cooldown.report(
            listOf(first, second),
            recognized = listOf(OcrTextBlock("New dialogue", first)),
            nowMs = 1_100,
        )
        assertEquals(listOf(first), cooldown.eligible(listOf(first, second), nowMs = 1_200))
    }
}
