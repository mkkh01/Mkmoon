package com.arabgame.translate

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log

/**
 * مدير التقاط الشاشة: يفصل مسؤولية MediaProjection / VirtualDisplay / ImageReader
 * بعيداً عن منطق المعالجة. يسلم إطارات الشاشة (Bitmap) للمتحكم عندما يطلب
 * إطاراً (لتقليل استهلاك المعالج — لا يحلّل كل إطار بأقصى سرعة).
 */
class ScreenCaptureManager(private val context: Context) {

    private val tag = "ScreenCapture"

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    var captureWidth: Int = 0
        private set
    var captureHeight: Int = 0
        private set
    var captureDensity: Int = 0
        private set

    @Volatile var isActive: Boolean = false
        private set

    /** يطلب المتحكم إطاراً؛ الإطار التالي يُسلَّم مرة واحدة ثم يُعاد الطلب. */
    @Volatile private var captureRequested = false

    var onFrame: ((Bitmap) -> Unit)? = null
    var onStopped: (() -> Unit)? = null

    fun start(resultCode: Int, data: android.content.Intent): Boolean {
        if (isActive) stop()
        try {
            val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(resultCode, data)
            if (projection == null) {
                Log.e(tag, "getMediaProjection returned null")
                return false
            }
            mediaProjection = projection

            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(tag, "MediaProjection stopped by system/user")
                    if (isActive) {
                        stop()
                        onStopped?.invoke()
                    }
                }
            }
            projectionCallback = callback
            projection.registerCallback(callback, Handler(Looper.getMainLooper()))

            val thread = HandlerThread("ScreenCaptureThread").apply { start() }
            captureThread = thread
            val handler = Handler(thread.looper)
            captureHandler = handler

            val metrics = getRealDisplayMetrics()
            captureWidth = metrics.first
            captureHeight = metrics.second
            captureDensity = metrics.third

            val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
            reader.setOnImageAvailableListener({ imgReader -> onImageAvailable(imgReader) }, handler)
            imageReader = reader

            val vd = projection.createVirtualDisplay(
                "ScreenTranslatorCapture",
                captureWidth, captureHeight, captureDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, handler
            )
            if (vd == null) {
                Log.e(tag, "createVirtualDisplay returned null")
                stop()
                return false
            }
            virtualDisplay = vd
            isActive = true
            Log.i(tag, "Capture started: ${captureWidth}x${captureHeight} @${captureDensity}dpi")
            return true
        } catch (e: Exception) {
            Log.e(tag, "start failed: ${e.message}", e)
            stop()
            return false
        }
    }

    /** يطلب إطاراً فورياً (يُستخدم عند اكتشاف تغيّر أو عند التفاعل). */
    fun requestFrame() {
        captureRequested = true
    }

    fun onConfigurationChanged() {
        if (!isActive || mediaProjection == null) return
        val handler = captureHandler ?: return
        handler.postDelayed({
            try {
                checkAndResizeVirtualDisplay()
            } catch (e: Exception) {
                Log.w(tag, "Resize after rotation failed: ${e.message}")
            }
        }, 160L)
    }

    private fun onImageAvailable(reader: ImageReader) {
        if (!captureRequested) {
            drainReader(reader)
            return
        }
        captureRequested = false
        val image = safeAcquireLatest(reader) ?: return
        val bitmap = try {
            imageToBitmap(image, captureWidth, captureHeight)
        } finally {
            try { image.close() } catch (_: Exception) {}
        } ?: return
        if (!isActive) {
            try { bitmap.recycle() } catch (_: Exception) {}
            return
        }
        // حماية: خطأ في معالجة إطار واحد لا يُوقع التطبيق (يُسجل ويُتخطى الإطار)
        try {
            onFrame?.invoke(bitmap)
        } catch (e: Exception) {
            Log.e(tag, "onFrame error: ${e.message}", e)
            try { bitmap.recycle() } catch (_: Exception) {}
        }
    }

    private fun checkAndResizeVirtualDisplay() {
        val vd = virtualDisplay ?: return
        val handler = captureHandler ?: return
        val (newW, newH, newD) = getRealDisplayMetrics()
        if (newW <= 0 || newH <= 0) return
        if (newW == captureWidth && newH == captureHeight) return

        Log.i(tag, "Screen resized: ${captureWidth}x${captureHeight} -> ${newW}x${newH}")
        val oldReader = imageReader
        val newReader = ImageReader.newInstance(newW, newH, PixelFormat.RGBA_8888, 2)
        newReader.setOnImageAvailableListener({ imgReader -> onImageAvailable(imgReader) }, handler)
        imageReader = newReader
        captureWidth = newW
        captureHeight = newH
        captureDensity = newD

        vd.resize(newW, newH, newD)
        vd.setSurface(newReader.surface)
        try { oldReader?.close() } catch (_: Exception) {}
    }

    fun stop() {
        isActive = false
        captureRequested = false
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null

        val proj = mediaProjection
        val cb = projectionCallback
        mediaProjection = null
        projectionCallback = null
        if (proj != null) {
            if (cb != null) {
                try { proj.unregisterCallback(cb) } catch (_: Exception) {}
            }
            try { proj.stop() } catch (_: Exception) {}
        }
        try { captureThread?.quitSafely() } catch (_: Exception) {}
        captureThread = null
        captureHandler = null
    }

    private fun safeAcquireLatest(reader: ImageReader): Image? {
        return try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            Log.w(tag, "acquireLatestImage error: ${e.message}")
            null
        }
    }

    private fun drainReader(reader: ImageReader) {
        try {
            reader.acquireLatestImage()?.close()
        } catch (_: Exception) {}
    }

    private fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap? {
        var padded: Bitmap? = null
        return try {
            val planes = image.planes
            if (planes.isEmpty()) return null
            val plane = planes[0]
            val buffer = plane.buffer
            buffer.rewind()
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride <= 0 || rowStride < pixelStride * width) return null
            val rowPadding = rowStride - pixelStride * width
            val fullWidth = width + rowPadding / pixelStride
            if (fullWidth == width) {
                val exact = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                exact.copyPixelsFromBuffer(buffer)
                exact
            } else {
                padded = Bitmap.createBitmap(fullWidth, height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(buffer)
                Bitmap.createBitmap(padded, 0, 0, width, height)
            }
        } catch (e: Exception) {
            Log.e(tag, "imageToBitmap failed: ${e.message}")
            null
        } finally {
            try { padded?.recycle() } catch (_: Exception) {}
        }
    }

    private fun getRealDisplayMetrics(): Triple<Int, Int, Int> {
        return try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
            val dpi = context.resources.displayMetrics.densityDpi.coerceAtLeast(160)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return Triple(bounds.width(), bounds.height(), dpi)
                }
            }
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay?.getRealMetrics(metrics)
            if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi.coerceAtLeast(160))
            } else {
                Triple(1080, 2340, dpi)
            }
        } catch (_: Exception) {
            Triple(1080, 2340, 320)
        }
    }
}
