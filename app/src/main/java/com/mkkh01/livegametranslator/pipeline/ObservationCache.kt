package com.mkkh01.livegametranslator.pipeline

import com.mkkh01.livegametranslator.core.model.Box
import com.mkkh01.livegametranslator.core.model.OcrTextBlock
import com.mkkh01.livegametranslator.ocr.TextNormalizer

/**
 * Retains the most recent successful OCR observations. Full scans replace all observations;
 * partial scans replace only observations intersecting the scanned areas; failures preserve the
 * last known-good result.
 */
class ObservationCache {

    private var last: List<OcrTextBlock> = emptyList()
    private var missedCounts: HashMap<String, Int> = HashMap()
    private var truncatedCounts: HashMap<String, Int> = HashMap()

    private var lastFailure: OcrScanResult.Failure? = null

    fun apply(result: OcrScanResult): List<OcrTextBlock> {
        when (result) {
            is OcrScanResult.FullSuccess -> {
                last = mergeFullSuccess(result.blocks)
                lastFailure = null
            }
            is OcrScanResult.PartialSuccess -> {
                val scanned = result.regions
                if (scanned.isNotEmpty()) {
                    last = mergePartialSuccess(scanned, result.blocks)
                }
                lastFailure = null
            }
            is OcrScanResult.Failure -> lastFailure = result
        }
        return last
    }

    private fun mergeFullSuccess(incoming: List<OcrTextBlock>): List<OcrTextBlock> {
        if (incoming.isEmpty() || last.isEmpty()) {
            missedCounts.clear()
            truncatedCounts.clear()
            return incoming
        }

        val nextMissed = HashMap<String, Int>()
        val nextTruncated = HashMap<String, Int>()
        val merged = ArrayList<OcrTextBlock>(maxOf(last.size, incoming.size))
        val consumedIncoming = BooleanArray(incoming.size)

        for (existing in last) {
            val matchingIndices = incoming.indices.filter { idx ->
                !consumedIncoming[idx] && boxesRelated(existing.box, incoming[idx].box)
            }

            if (matchingIndices.isEmpty()) {
                // Only preserve a transiently missed block if at least one other block still matches
                // (same static page, not a completely new screen) and only for 1 missed full scan.
                val samePageAnchor = incoming.any { inc ->
                    last.any { prev ->
                        boxesRelated(prev.box, inc.box) &&
                            TextNormalizer.isPracticallySame(prev.text, inc.text)
                    }
                }
                val key = blockKey(existing)
                val misses = (missedCounts[key] ?: 0) + 1
                if (samePageAnchor && misses < MAX_TRANSIENT_MISSES) {
                    nextMissed[key] = misses
                    merged.add(existing)
                }
                continue
            }

            if (matchingIndices.size == 1) {
                val idx = matchingIndices.first()
                val candidate = incoming[idx]
                if (isTruncatedFragment(existing, candidate)) {
                    val key = blockKey(existing)
                    val count = (truncatedCounts[key] ?: 0) + 1
                    if (count < MAX_TRUNCATED_CONFIRMATIONS) {
                        nextTruncated[key] = count
                        consumedIncoming[idx] = true
                        merged.add(existing)
                        continue
                    }
                }
            }

            for (idx in matchingIndices) {
                consumedIncoming[idx] = true
                merged.add(incoming[idx])
            }
        }

        for (idx in incoming.indices) {
            if (!consumedIncoming[idx]) {
                merged.add(incoming[idx])
            }
        }

        missedCounts = nextMissed
        truncatedCounts = nextTruncated
        return merged
    }

    private fun mergePartialSuccess(
        scanned: List<Box>,
        incoming: List<OcrTextBlock>,
    ): List<OcrTextBlock> {
        if (last.isEmpty()) return incoming

        val kept = ArrayList<OcrTextBlock>(last.size)
        val consumedIncoming = BooleanArray(incoming.size)

        for (existing in last) {
            val coverage = maxCoverageRatio(existing.box, scanned)
            if (coverage <= 0f) {
                kept.add(existing)
                continue
            }

            val overlappingIndices = incoming.indices.filter { idx ->
                !consumedIncoming[idx] && boxesRelated(existing.box, incoming[idx].box)
            }

            // A partial region scan that only clips a corner of an existing block must not wipe it.
            if (coverage < MIN_PARTIAL_COVERAGE && overlappingIndices.isEmpty()) {
                kept.add(existing)
                continue
            }

            if (overlappingIndices.isEmpty() && coverage < MIN_EMPTY_REPLACE_COVERAGE) {
                kept.add(existing)
                continue
            }

            if (overlappingIndices.isNotEmpty() && isCombinedTruncated(existing, overlappingIndices.map { incoming[it] })) {
                for (idx in overlappingIndices) {
                    consumedIncoming[idx] = true
                }
                kept.add(existing)
                continue
            }

            // Otherwise, this existing block is legitimately replaced by the scanned result.
        }

        for (idx in incoming.indices) {
            if (!consumedIncoming[idx]) {
                kept.add(incoming[idx])
            }
        }
        return kept
    }

    private fun isTruncatedFragment(existing: OcrTextBlock, candidate: OcrTextBlock): Boolean {
        val existingCompact = TextNormalizer.compact(existing.text)
        val candidateCompact = TextNormalizer.compact(candidate.text)
        if (existingCompact.length < MIN_SUBSTANTIAL_CHARS) return false
        if (candidateCompact.isEmpty()) return true
        if (candidateCompact.length >= (existingCompact.length * TRUNCATED_RATIO).toInt()) return false
        return existingCompact.contains(candidateCompact)
    }

    private fun isCombinedTruncated(existing: OcrTextBlock, candidates: List<OcrTextBlock>): Boolean {
        val existingCompact = TextNormalizer.compact(existing.text)
        if (existingCompact.length < MIN_SUBSTANTIAL_CHARS) return false
        val combinedCompact = candidates.joinToString("") { TextNormalizer.compact(it.text) }
        if (combinedCompact.length >= (existingCompact.length * TRUNCATED_RATIO).toInt()) return false
        return candidates.all { existingCompact.contains(TextNormalizer.compact(it.text)) }
    }

    private fun boxesRelated(a: Box, b: Box): Boolean {
        val intersection = a.intersect(b) ?: return false
        val minArea = minOf(a.area, b.area).coerceAtLeast(1L)
        return intersection.area.toFloat() / minArea.toFloat() >= 0.35f || a.iou(b) >= 0.15f
    }

    private fun maxCoverageRatio(target: Box, regions: List<Box>): Float {
        val area = target.area.coerceAtLeast(1L).toFloat()
        var maxRatio = 0f
        for (region in regions) {
            val inter = target.intersect(region) ?: continue
            val ratio = inter.area.toFloat() / area
            if (ratio > maxRatio) maxRatio = ratio
        }
        return maxRatio
    }

    private fun blockKey(block: OcrTextBlock): String =
        "${block.box.left / 16}_${block.box.top / 16}_${TextNormalizer.compact(block.text).take(24)}"

    fun snapshot(): List<OcrTextBlock> = last

    fun clear() {
        last = emptyList()
        missedCounts.clear()
        truncatedCounts.clear()
        lastFailure = null
    }

    val size: Int get() = last.size
    val failure: OcrScanResult.Failure? get() = lastFailure

    private companion object {
        const val MAX_TRANSIENT_MISSES = 2
        const val MAX_TRUNCATED_CONFIRMATIONS = 2
        const val MIN_SUBSTANTIAL_CHARS = 16
        const val TRUNCATED_RATIO = 0.6f
        const val MIN_PARTIAL_COVERAGE = 0.45f
        const val MIN_EMPTY_REPLACE_COVERAGE = 0.75f
    }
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
