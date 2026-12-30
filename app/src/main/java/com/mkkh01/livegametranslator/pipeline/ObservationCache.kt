package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrTextBlock

/**
 * Retains the most recent successful OCR observations. Full scans replace all observations;
 * partial scans replace only observations intersecting the scanned areas; failures preserve the
 * last known-good result.
 */
class ObservationCache {

    private var last: List<OcrTextBlock> = emptyList()

    private var lastFailure: OcrScanResult.Failure? = null

    fun apply(result: OcrScanResult): List<OcrTextBlock> {
        when (result) {
            is OcrScanResult.FullSuccess -> {
                last = result.blocks
                lastFailure = null
            }
            is OcrScanResult.PartialSuccess -> {
                val scanned = result.regions
                if (scanned.isNotEmpty()) {
                    last = last.filterNot { existing ->
                        scanned.any { region -> existing.box.intersects(region) }
                    } + result.blocks
                }
                lastFailure = null
            }
            is OcrScanResult.Failure -> lastFailure = result
        }
        return last
    }

    fun snapshot(): List<OcrTextBlock> = last

    fun clear() {
        last = emptyList()
        lastFailure = null
    }

    val size: Int get() = last.size
    val failure: OcrScanResult.Failure? get() = lastFailure
}

sealed interface OcrScanResult {
    data class FullSuccess(val blocks: List<OcrTextBlock>) : OcrScanResult
    data class PartialSuccess(
        val regions: List<Box>,
        val blocks: List<OcrTextBlock>,
    ) : OcrScanResult
    data class Failure(val mode: Mode, val reason: String) : OcrScanResult

    enum class Mode { FULL, PARTIAL }
}
