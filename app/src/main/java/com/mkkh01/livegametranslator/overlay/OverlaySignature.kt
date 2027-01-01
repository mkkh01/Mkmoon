package com.mkkh01.livegametranslator.overlay

import com.mkkh01.livegametranslator.core.model.Box

/**
 * Builds a signature of the currently visible labels so the overlay renderer can tell "nothing
 * changed" from "a new text appeared / moved / disappeared" and skip re-displaying unchanged
 * translations on every frame. Pure Kotlin, unit tested.
 */
object OverlaySignature {

    fun signature(labels: List<VisibleLabel>): String =
        labels.distinctBy { "${it.id}:${it.box.left},${it.box.top},${it.box.right},${it.box.bottom}:${it.text}" }
            .sortedBy { it.id }
            .joinToString("|") { label ->
                "${label.id}:${label.box.left},${label.box.top},${label.box.right},${label.box.bottom}:${label.text}"
            }

    data class VisibleLabel(
        val id: Long,
        val box: Box,
        val text: String,
    )
}
