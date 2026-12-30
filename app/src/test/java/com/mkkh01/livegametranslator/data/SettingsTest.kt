package com.mkkh01.livegametranslator.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsTest {

    @Test
    fun `game mode preserves configured analysis rate and capture scale`() {
        val normal = TranslatorSettings(analysisFps = 4, captureScale = 1)
        val game = normal.copy(gameMode = true)

        assertEquals(normal.effectiveAnalysisFps, game.effectiveAnalysisFps)
        assertEquals(normal.effectiveCaptureScale, game.effectiveCaptureScale)
    }

    @Test
    fun `battery saver still applies its configured workload limits`() {
        val settings = TranslatorSettings(
            analysisFps = 4,
            captureScale = 1,
            batterySaver = true,
            gameMode = true,
        )

        assertEquals(2, settings.effectiveAnalysisFps)
        assertEquals(2, settings.effectiveCaptureScale)
    }
}
