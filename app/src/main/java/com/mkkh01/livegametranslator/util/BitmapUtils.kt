package com.mkkh01.livegametranslator.util

import android.graphics.Bitmap
import android.media.Image
import android.os.Build

object BitmapUtils {

    /**
     * Copies an RGBA_8888 [Image] (as delivered by ImageReader) into a Bitmap, honouring the row
     * stride padding. The Image is *not* closed here: the caller owns it.
     *
     * [reuse] lets the capture thread recycle one bitmap instead of allocating ~10 MB per frame:
     * the constant allocation churn was a real ANR/OOM source while a game was rendering.
     * The returned bitmap is always owned by the caller (never the reused instance if resized).
     */
    fun imageToBitmap(image: Image, reuse: Bitmap? = null): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0 || pixelStride <= 0) return null

        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + if (rowPadding > 0) rowPadding / pixelStride else 0

        val target = if (reuse != null &&
            !reuse.isRecycled &&
            reuse.width == paddedWidth &&
            reuse.height == height
        ) {
            reuse
        } else {
            Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        }
        buffer.rewind()
        target.copyPixelsFromBuffer(buffer)
        return if (paddedWidth == width) {
            target
        } else {
            // Row padding: crop once. The padded buffer is kept for reuse by the caller.
            val cropped = Bitmap.createBitmap(target, 0, 0, width, height)
            cropped
        }
    }

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
}
