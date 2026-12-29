package com.mkkh01.livegametranslator.detection

/** Converts ARGB frames into downscaled luminance frames. Pure Kotlin, fully unit tested. */
object FramePreprocessor {

    private const val R_WEIGHT = 77
    private const val G_WEIGHT = 150
    private const val B_WEIGHT = 29

    /**
     * Builds a [LumaFrame] using single-pixel sampling for speed.
     *
     * @param argb row-major ARGB pixels of the captured frame
     * @param width full frame width
     * @param height full frame height
     * @param scale integer downscale factor (>= 1)
     * @param reuse optional buffer that is reused when it has the exact required size
     */
    fun toLuma(
        argb: IntArray,
        width: Int,
        height: Int,
        scale: Int,
        reuse: ByteArray? = null,
    ): LumaFrame {
        require(width > 0 && height > 0) { "frame must not be empty" }
        require(argb.size >= width * height) { "pixel buffer smaller than frame" }
        val factor = scale.coerceAtLeast(1)
        val outW = (width / factor).coerceAtLeast(1)
        val outH = (height / factor).coerceAtLeast(1)
        val needed = outW * outH
        val out = if (reuse != null && reuse.size == needed) reuse else ByteArray(needed)

        var index = 0
        for (y in 0 until outH) {
            val srcRow = (y * factor) * width
            for (x in 0 until outW) {
                val c = argb[srcRow + x * factor]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                out[index++] = (((r * R_WEIGHT) + (g * G_WEIGHT) + (b * B_WEIGHT)) shr 8).toByte()
            }
        }
        return LumaFrame(
            width = outW,
            height = outH,
            sourceWidth = width,
            sourceHeight = height,
            scale = factor,
            pixels = out,
        )
    }
}
