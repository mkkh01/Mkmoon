package com.mkkh01.livegametranslator.overlay

import com.mkkh01.livegametranslator.core.model.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class OverlaySignatureTest {

    private val label = OverlaySignature.VisibleLabel(1L, Box(10, 20, 100, 40), "مرحبا")

    @Test
    fun `same labels produce the same signature`() {
        assertEquals(
            OverlaySignature.signature(listOf(label)),
            OverlaySignature.signature(listOf(label)),
        )
    }

    @Test
    fun `a new label changes the signature`() {
        val withNew = listOf(label, OverlaySignature.VisibleLabel(2L, Box(10, 60, 100, 80), "عالم"))
        assertNotEquals(
            OverlaySignature.signature(listOf(label)),
            OverlaySignature.signature(withNew),
        )
    }

    @Test
    fun `a moved box changes the signature`() {
        val moved = label.copy(box = Box(10, 25, 100, 45))
        assertNotEquals(
            OverlaySignature.signature(listOf(label)),
            OverlaySignature.signature(listOf(moved)),
        )
    }

    @Test
    fun `a changed translation changes the signature`() {
        val changedText = label.copy(text = "مرحبتين")
        assertNotEquals(
            OverlaySignature.signature(listOf(label)),
            OverlaySignature.signature(listOf(changedText)),
        )
    }

    @Test
    fun `a removed label changes the signature`() {
        assertNotEquals(
            OverlaySignature.signature(listOf(label)),
            OverlaySignature.signature(emptyList()),
        )
    }

    @Test
    fun `order matters so reordering is treated as a change`() {
        val a = OverlaySignature.VisibleLabel(1L, Box(0, 0, 10, 10), "x")
        val b = OverlaySignature.VisibleLabel(2L, Box(0, 20, 10, 30), "y")
        assertNotEquals(
            OverlaySignature.signature(listOf(a, b)),
            OverlaySignature.signature(listOf(b, a)),
        )
    }
}
