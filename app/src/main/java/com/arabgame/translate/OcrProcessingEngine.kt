package com.arabgame.translate

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * محرك معالجة OCR: تنفيذ متسلسل (لا تراكم مهام)، ويستخدم **أحدث إطار صالح**
 * بدل تحليل كل إطار. الموارد تُغلق عند إيقاف الجلسة.
 */
class OcrProcessingEngine(
    private val maxLongSide: Int = 2400
) {
    private val tag = "OcrEngine"
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)

    private var recognizer: TextRecognizer? = null
    private var latestBitmap: Bitmap? = null
    private var latestCallback: ((Text?) -> Unit)? = null

    fun process(bitmap: Bitmap, onResult: (Text?) -> Unit) {
        if (!busy.compareAndSet(false, true)) {
            // يوجد طلب قيد التنفيذ: احتفظ بأحدث إطار فقط (أحدث نتيجة صالحة)
            try { latestBitmap?.recycle() } catch (_: Exception) {}
            latestBitmap = bitmap
            latestCallback = onResult
            return
        }
        submit(bitmap, onResult)
    }

    private fun submit(bitmap: Bitmap, onResult: (Text?) -> Unit) {
        val ocrBitmap = maybeScaleForOcr(bitmap)
        val ownsScaled = ocrBitmap !== bitmap
        if (ownsScaled) {
            try { bitmap.recycle() } catch (_: Exception) {}
        }
        executor.execute {
            try {
                val rec = recognizer ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    .also { recognizer = it }
                val input = InputImage.fromBitmap(ocrBitmap, 0)
                rec.process(input)
                    .addOnSuccessListener { text -> deliver(text, onResult, ocrBitmap, ownsScaled) }
                    .addOnFailureListener { e ->
                        Log.e(tag, "OCR failed: ${e.message}")
                        deliver(null, onResult, ocrBitmap, ownsScaled)
                    }
            } catch (e: Exception) {
                Log.e(tag, "OCR error: ${e.message}", e)
                deliver(null, onResult, ocrBitmap, ownsScaled)
            }
        }
    }

    private fun deliver(text: Text?, callback: ((Text?) -> Unit), ocrBitmap: Bitmap, ownsScaled: Boolean) {
        try {
            if (ownsScaled) ocrBitmap.recycle()
        } catch (_: Exception) {}
        busy.set(false)
        val nextBitmap = latestBitmap
        val nextCallback = latestCallback
        latestBitmap = null
        latestCallback = null
        mainHandler.post { callback(text) }
        if (nextBitmap != null && nextCallback != null) {
            submit(nextBitmap, nextCallback)
        }
    }

    private fun maybeScaleForOcr(bitmap: Bitmap): Bitmap {
        val longSide = maxOf(bitmap.width, bitmap.height)
        if (longSide <= maxLongSide) return bitmap
        val scale = maxLongSide.toFloat() / longSide.toFloat()
        val newW = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val newH = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return try {
            Bitmap.createScaledBitmap(bitmap, newW, newH, true)
        } catch (_: Exception) {
            bitmap
        }
    }

    fun close() {
        try { recognizer?.close() } catch (_: Exception) {}
        recognizer = null
        try { latestBitmap?.recycle() } catch (_: Exception) {}
        latestBitmap = null
        executor.shutdownNow()
    }
}
