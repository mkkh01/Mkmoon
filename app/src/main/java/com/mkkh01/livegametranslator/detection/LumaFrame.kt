package com.mkkh01.livegametranslator.detection

/**
 * Downscaled grayscale snapshot used for change detection.
 *
 * @param width downscaled width
 * @param height downscaled height
 * @param sourceWidth width of the original captured frame (pixels)
 * @param sourceHeight height of the original captured frame (pixels)
 * @param scale the integer downscale factor applied to the source frame
 * @param pixels row-major luminance bytes, length == width * height
 */
data class LumaFrame(
    val width: Int,
    val height: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val scale: Int,
    val pixels: ByteArray,
) {
    fun lumaAt(x: Int, y: Int): Int = pixels[y * width + x].toInt() and 0xFF

    /**
     * Returns a snapshot with its own pixel array. The detector keeps the previous frame across
     * calls while the pipeline reuses one luminance buffer for every new frame, so without this
     * copy the previous frame would be overwritten before the comparison and no change would ever
     * be detected.
     */
    fun snapshot(): LumaFrame = LumaFrame(width, height, sourceWidth, sourceHeight, scale, pixels.copyOf())
}
