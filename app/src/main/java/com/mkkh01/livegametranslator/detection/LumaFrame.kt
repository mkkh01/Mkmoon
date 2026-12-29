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
}
