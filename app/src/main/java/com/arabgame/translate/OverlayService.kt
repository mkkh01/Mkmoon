package com.arabgame.translate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * خدمة تعمل في الخلفية وتقوم بثلاث مهام:
 * 1) عرض نافذة عائمة قابلة للتحريك فوق أي تطبيق/لعبة.
 * 2) التقاط الشاشة عبر MediaProjection وتشغيل OCR (ML Kit) لاستخراج النص المرسوم.
 * 3) إرسال النص المستخرج إلى TranslationHub لترجمته وعرضه.
 */
class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private var translationText: TextView? = null
    private lateinit var params: WindowManager.LayoutParams

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var ocrScope: CoroutineScope? = null
    private var ocrJob: Job? = null
    private var recognizer: com.google.mlkit.vision.text.TextRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())

    private var lastCapture = 0L
    private var lastShown = ""
    private var captureActive = false

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        const val CHANNEL_ID = "arabgame_overlay"
        var isRunning = false
    }

    override fun onCreate() {
        super.onCreate()
        try {
            TranslationCache.init(this)
        } catch (_: Exception) {}
        try {
            TranslationHub.setListener { showTranslation(it) }
        } catch (_: Exception) {}
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // إذن الخدمة المقدمة: MediaProjection
        startForegroundSafely()

        // توافق كامل على جميع الإصدارات (deprecated لكنه يعمل على كل شيء)
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data != null) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            // إذا كان هناك التقاط سابق فعّال، أعد ضبطه أولاً
            if (captureActive) stopCapture()
            startCapture(resultCode, data)
        }
        showOverlay()
        isRunning = true
        return START_STICKY
    }

    private fun startForegroundSafely() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                startForeground(
                    1,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                @Suppress("DEPRECATION")
                startForeground(1, buildNotification())
            }
        } catch (e: Exception) {
            android.util.Log.e("OverlayService", "startForeground failed: ${e.message}")
        }
    }

    private fun showOverlay() {
        if (overlayView != null) return
        try {
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val inflater = LayoutInflater.from(this)
            overlayView = inflater.inflate(R.layout.overlay_bubble, null)
            translationText = overlayView!!.findViewById(R.id.tvTranslation)
            translationText?.text = "بانتظار النصوص..."

            params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            params.gravity = Gravity.TOP or Gravity.START
            params.x = 0
            params.y = 250
            windowManager.addView(overlayView, params)
            setupDrag()
        } catch (e: Exception) {
            android.util.Log.e("OverlayService", "showOverlay failed: ${e.message}")
            overlayView = null
            translationText = null
        }
    }

    private fun setupDrag() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        overlayView?.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    try { windowManager.updateViewLayout(overlayView, params) } catch (_: Exception) {}
                    true
                }
                else -> false
            }
        }
    }

    private fun showTranslation(text: String) {
        if (text == lastShown) return
        lastShown = text
        handler.post {
            try { translationText?.text = text } catch (_: Exception) {}
        }
    }

    // ---------- الالتقاط والـ OCR ----------

    private fun startCapture(resultCode: Int, data: Intent) {
        if (captureActive) stopCapture()
        captureActive = true
        ocrScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ocrJob = ocrScope?.coroutineContext?.get(Job)
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, data)
            if (mediaProjection == null) {
                captureActive = false
                android.util.Log.e("OverlayService", "getMediaProjection returned null")
                return
            }

            val metrics = getScreenMetrics()
            val width = metrics.first
            val height = metrics.second
            val density = metrics.third

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            val reader = imageReader ?: return
            reader.setOnImageAvailableListener({ imgReader ->
                onImageAvailable(imgReader, width, height)
            }, null)

            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "ArabGameCapture",
                width, height, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, null
            )
            if (virtualDisplay == null) {
                captureActive = false
                android.util.Log.e("OverlayService", "createVirtualDisplay returned null")
            }
        } catch (e: Exception) {
            android.util.Log.e("OverlayService", "startCapture failed: ${e.message}")
            stopCapture()
        }
    }

    private fun stopCapture() {
        captureActive = false
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
        try { ocrJob?.cancel() } catch (_: Exception) {}
        ocrJob = null
        ocrScope = null
        try { recognizer?.close() } catch (_: Exception) {}
        recognizer = null
    }

    private fun onImageAvailable(reader: ImageReader, width: Int, height: Int) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastCapture < 800) {
                reader.acquireLatestImage()?.close()
                return
            }
            lastCapture = now
            val image = reader.acquireLatestImage() ?: return
            val bitmap = try {
                imageToBitmap(image, width, height)
            } finally {
                try { image.close() } catch (_: Exception) {}
            }
            if (bitmap == null) return
            val scope = ocrScope ?: return
            scope.launch {
                try {
                    val recognizer = getRecognizer()
                    val input = InputImage.fromBitmap(bitmap, 0)
                    recognizer.process(input)
                        .addOnSuccessListener { visionText ->
                            try {
                                val text = visionText.text
                                    .lines()
                                    .map { it.trim() }
                                    .filter { it.isNotBlank() && it.length > 1 }
                                    .joinToString(" ")
                                if (text.isNotBlank()) TranslationHub.submit(text)
                            } catch (_: Exception) {}
                        }
                        .addOnFailureListener {
                            // تجاهل أخطاء الإطار الواحد
                        }
                } catch (_: Exception) {
                    // تجاهل أخطاء الإطار الواحد
                }
            }
        } catch (_: Exception) {
            // تجاهل أخطاء الإطار الواحد
        }
    }

    private fun getScreenMetrics(): Triple<Int, Int, Int> {
        return try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val metrics = DisplayMetrics()
            val display = wm.defaultDisplay
            if (display != null) {
                @Suppress("DEPRECATION")
                display.getRealMetrics(metrics)
            }
            if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) {
                Triple(1080, 1920, 320)
            } else {
                Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            }
        } catch (_: Exception) {
            Triple(1080, 1920, 320)
        }
    }

    private fun getRecognizer(): com.google.mlkit.vision.text.TextRecognizer {
        if (recognizer == null) {
            recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
        return recognizer!!
    }

    private fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap? {
        try {
            val planes = image.planes
            if (planes == null || planes.isEmpty()) return null
            val plane = planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride <= 0 || rowStride < pixelStride * width) return null
            val rowPadding = rowStride - pixelStride * width
            val full = Bitmap.createBitmap(
                width + rowPadding / pixelStride, height,
                Bitmap.Config.ARGB_8888
            )
            full.copyPixelsFromBuffer(buffer)
            return Bitmap.createBitmap(full, 0, 0, width, height)
        } catch (e: Exception) {
            android.util.Log.e("OverlayService", "imageToBitmap failed: ${e.message}")
            return null
        }
    }

    // ---------- الإشعارات ----------

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val chan = NotificationChannel(
                    CHANNEL_ID, "ArabGame Translate",
                    NotificationManager.IMPORTANCE_LOW
                )
                nm.createNotificationChannel(chan)
            } catch (_: Exception) {}
        }
    }

    private fun buildNotification(): Notification =
        try {
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("ArabGame Translate")
                .setContentText("خدمة الترجمة تعمل في الخلفية")
                .setSmallIcon(R.drawable.ic_notification)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOngoing(true)
                .build()
        } catch (e: Exception) {
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("ArabGame Translate")
                .setContentText("تعمل في الخلفية")
                .setSmallIcon(R.drawable.ic_notification)
                .setOngoing(true)
                .build()
        }

    override fun onDestroy() {
        super.onDestroy()
        try { stopCapture() } catch (_: Exception) {}
        try {
            overlayView?.let { windowManager.removeView(it) }
        } catch (_: Exception) {}
        overlayView = null
        translationText = null
        try { TranslationHub.clearListener() } catch (_: Exception) {}
        try { TranslationCache.flush() } catch (_: Exception) {}
        isRunning = false
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
