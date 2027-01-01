package com.mkkh01.livegametranslator.detection

import com.mkkh01.livegametranslator.core.model.Box

/** Tunable thresholds of the change detection stage. */
data class ChangeDetectionConfig(
    /** Minimal absolute luminance delta that counts as "changed" for a single pixel. */
    val pixelThreshold: Int = 24,
    /** Tile edge length in *downscaled* pixels. */
    val tileSize: Int = 8,
    /** Fraction of changed pixels inside a tile required to mark the tile as changed. */
    val tileChangeRatio: Float = 0.10f,
    /** Morphological dilation radius (in tiles) used to merge nearby changed tiles. */
    val mergeRadiusTiles: Int = 1,
    /** Regions smaller than this fraction of the frame are ignored (counters, icons, noise). */
    val minRegionAreaRatio: Float = 0.0006f,
    /** Upper bound of regions forwarded to OCR per frame. */
    val maxRegions: Int = 8,
    /** Padding added around each detected region, in source pixels. */
    val paddingPx: Int = 4,
)

/**
 * Frame-differencing change detector.
 *
 * Pipeline: tile-level change mask -> morphological dilation (merge nearby areas) ->
 * connected components -> area filtering -> boxes in *source* (capture) coordinates.
 *
 * The detector is stateful: it keeps the previous luminance frame and returns an empty list
 * when the screen did not change at all, which is what keeps OCR and translation idle while
 * the player is not reading new dialogue.
 */
class ChangeDetector(private val config: ChangeDetectionConfig = ChangeDetectionConfig()) {

    private var previous: LumaFrame? = null
    private var fullFramePending = true
    @Volatile
    private var gameMode = false

    fun setGameMode(enabled: Boolean) {
        if (gameMode == enabled) return
        gameMode = enabled
        reset()
    }

    fun reset() {
        previous = null
        fullFramePending = true
    }

    /** Marks the next analysed frame as "analyse everything" (used after a pause/resume). */
    fun requestFullFrame() {
        fullFramePending = true
    }

    fun detect(current: LumaFrame): List<Box> {
        val prev = previous
        // Defensive copy: the pipeline reuses one luminance buffer per frame, so the previous
        // frame must be snapshotted before the next frame overwrites it.
        previous = current.snapshot()

        val mustAnalyseAll = fullFramePending ||
            prev == null ||
            prev.width != current.width ||
            prev.height != current.height ||
            prev.scale != current.scale
        if (mustAnalyseAll) {
            fullFramePending = false
            return listOf(Box.ofSize(current.sourceWidth, current.sourceHeight))
        }

        val mask = buildTileMask(prev, current)
        if (!mask.any { it }) return emptyList()

        val dilated = if (config.mergeRadiusTiles > 0) {
            dilate(mask, current.tilesX, current.tilesY, config.mergeRadiusTiles)
        } else {
            mask
        }
        val components = connectedComponents(dilated, current.tilesX, current.tilesY)
        if (components.isEmpty()) return emptyList()

        val minArea = (current.sourceWidth.toLong() * current.sourceHeight.toLong() *
            config.minRegionAreaRatio.toDouble()).toLong().coerceAtLeast(1L)
        val tile = config.tileSize
        val scale = current.scale

        return components.mapNotNull { c ->
            val box = Box(
                left = c.x0 * tile * scale,
                top = c.y0 * tile * scale,
                right = minOf((c.x1 + 1) * tile * scale, current.sourceWidth),
                bottom = minOf((c.y1 + 1) * tile * scale, current.sourceHeight),
            )
                .expand(config.paddingPx, config.paddingPx)
                .clampTo(current.sourceWidth, current.sourceHeight)
            if (box.area >= minArea) box else null
        }
            .sortedByDescending { it.area }
            .take(config.maxRegions)
    }

    private fun buildTileMask(prev: LumaFrame, current: LumaFrame): BooleanArray {
        val w = current.width
        val h = current.height
        val tilesX = current.tilesX
        val tilesY = current.tilesY
        val mask = BooleanArray(tilesX * tilesY)
        val cur = current.pixels
        val old = prev.pixels
        val threshold = if (gameMode) 32 else config.pixelThreshold
        val requiredRatio = if (gameMode) 0.16f else config.tileChangeRatio
        val tile = config.tileSize

        for (ty in 0 until tilesY) {
            val yStart = ty * tile
            val yEnd = minOf(yStart + tile, h)
            for (tx in 0 until tilesX) {
                val xStart = tx * tile
                val xEnd = minOf(xStart + tile, w)
                var changed = 0
                var total = 0
                for (y in yStart until yEnd) {
                    val row = y * w
                    for (x in xStart until xEnd) {
                        total++
                        val delta = (cur[row + x].toInt() and 0xFF) - (old[row + x].toInt() and 0xFF)
                        if (delta >= threshold || delta <= -threshold) changed++
                    }
                }
                if (total > 0 && changed.toFloat() / total >= requiredRatio) {
                    mask[ty * tilesX + tx] = true
                }
            }
        }
        return mask
    }

    private fun dilate(mask: BooleanArray, tilesX: Int, tilesY: Int, radius: Int): BooleanArray {
        val out = BooleanArray(mask.size)
        for (y in 0 until tilesY) {
            for (x in 0 until tilesX) {
                if (!mask[y * tilesX + x]) continue
                val y0 = maxOf(0, y - radius)
                val y1 = minOf(tilesY - 1, y + radius)
                val x0 = maxOf(0, x - radius)
                val x1 = minOf(tilesX - 1, x + radius)
                for (yy in y0..y1) {
                    for (xx in x0..x1) out[yy * tilesX + xx] = true
                }
            }
        }
        return out
    }

    private data class TileComponent(val x0: Int, val y0: Int, val x1: Int, val y1: Int)

    private fun connectedComponents(mask: BooleanArray, tilesX: Int, tilesY: Int): List<TileComponent> {
        val visited = BooleanArray(mask.size)
        val stack = IntArray(mask.size)
        val result = ArrayList<TileComponent>()
        for (start in mask.indices) {
            if (!mask[start] || visited[start]) continue
            var top = 0
            stack[top++] = start
            visited[start] = true
            var minX = Int.MAX_VALUE
            var minY = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE
            var maxY = Int.MIN_VALUE
            while (top > 0) {
                val idx = stack[--top]
                val cx = idx % tilesX
                val cy = idx / tilesX
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = cx + dx
                        val ny = cy + dy
                        if (nx < 0 || ny < 0 || nx >= tilesX || ny >= tilesY) continue
                        val nIdx = ny * tilesX + nx
                        if (mask[nIdx] && !visited[nIdx]) {
                            visited[nIdx] = true
                            stack[top++] = nIdx
                        }
                    }
                }
            }
            result.add(TileComponent(minX, minY, maxX, maxY))
        }
        return result
    }

    private val LumaFrame.tilesX: Int get() = (width + config.tileSize - 1) / config.tileSize
    private val LumaFrame.tilesY: Int get() = (height + config.tileSize - 1) / config.tileSize
}
