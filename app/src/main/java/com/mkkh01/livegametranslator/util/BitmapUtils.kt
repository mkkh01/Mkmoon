package com.mkkh01.livegametranslator.util

import android.graphics.Bitmap
import android.media.Image
import android.os.Build

object BitmapUtils {

    /**
     * Copies an RGBA_8888 [Image] (as delivered by ImageReader) into a Bitmap, honouring the
     * row stride padding. The Image is *not* closed here: the caller owns it.
     */
    fun imageToBitmap(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0 || pixelStride <= 0) return null

        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + if (rowPadding > 0) rowPadding / pixelStride else 0

        val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)
        return if (paddedWidth == width) {
            padded
        } else {
            val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
            padded.recycle()
            cropped
        }
    }

    /** Fallback for API levels where Image.toBitmap() exists but row padding handling differs. */
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
}
