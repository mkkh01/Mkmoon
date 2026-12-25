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
import android.view.WindowManager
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
 * 1) التقاط الشاشة عبر MediaProjection.
 * 2) استخراج النصوص عبر ML Kit OCR مع Bounding Boxes — تحديد موقع كل نص.
 * 3) ترجمة النصوص إلى العربية وعرضها فوق النص الأصلي في نفس موقعه.
 *
 * السلسلة: Screen Capture → OCR → Text Detection (boxes) → Translation → Arabic Overlay
 */
class OverlayService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var ocrScope: CoroutineScope? = null
    private var ocrJob: Job? = null
    private var recognizer: com.google.mlkit.vision.text.TextRecognizer? = null
    private var lastCapture = 0L
    private var lastHash = 0L
    private var captureActive = false
    private val pendingTranslations = HashMap<String, Long>()
    private val pendingLock = Any()

    private val handler = Handler(Looper.getMainLooper())

    // لا نعيد تشغيل OCR على شاشة لم تتغير
    private val FRAME_COOLDOWN_MS = 1100L

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        const val CHANNEL_ID = "arabgame_overlay"
        var isRunning = false
    }

    // حالة الخدمة الظاهرة للمستخدم عبر الإشعار + السجل
    private var overlayStatus = "جاري التهيئة..."
    private var lastNotificationPush = 0L
    private val statusLock = Any()

    override fun onCreate() {
        super.onCreate()
        try { TranslationCache.init(this) } catch (_: Exception) {}
        try { ArabicOverlayManager.init(this) } catch (_: Exception) {}
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafely()

        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data != null) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            if (captureActive) stopCapture()
            startCapture(resultCode, data)
        }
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

    // ---------- الالتقاط والـ OCR ----------

    private fun startCapture(resultCode: Int, data: Intent) {
        if (captureActive) stopCapture()
        try { Translator.ensureModel() } catch (_: Exception) {}
        captureActive = true
        lastHash = 0L
        ocrScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ocrJob = ocrScope?.coroutineContext?.get(Job)
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, data)
            if (mediaProjection == null) {
                captureActive = false
                android.util.Log.e("OverlayService", "getMediaProjection returned null")
                synchronized(statusLock) { overlayStatus = "فشل التقاط الشاشة (MediaProjection)" }
                pushNotificationStatus()
                return
            }

            val metrics = getScreenMetrics()
            val width = metrics.first
            val height = metrics.second
            val density = metrics.third

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            val reader = imageReader ?: return
            reader.setOnImageAvailableListener({ imgReader ->
                val scope = ocrScope
                scope?.launch {
                    processFrame(imgReader, width, height)
                }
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
        synchronized(pendingLock) { pendingTranslations.clear() }
    }

    private fun processFrame(reader: ImageReader, width: Int, height: Int) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastCapture < FRAME_COOLDOWN_MS) {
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

            // تجاهل الإطارات المتطابقة (الشاشة ثابتة)
            val hash = sampleHash(bitmap)
            if (hash == lastHash) return
            lastHash = hash

            processBitmapsOCR(bitmap)
        } catch (e: Exception) {
            // تجاهل أخطاء الإطار الواحد
        }
    }

    private fun processBitmapsOCR(bitmap: Bitmap) {
        val scope = ocrScope ?: return
        android.util.Log.d("OverlayService", "OCR frame: ${bitmap.width}x${bitmap.height}")
        try {
            val recognizer = getRecognizer()
            val input = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(input)
                .addOnSuccessListener { visionText ->
                    handler.post {
                        try { onOcrComplete(visionText) } catch (_: Exception) {}
                    }
                }
                .addOnFailureListener { e ->
                    android.util.Log.e("OverlayService", "OCR failed: ${e.message}")
                    synchronized(statusLock) { overlayStatus = "فشل OCR: ${e.message ?: "؟"}" }
                    pushNotificationStatus()
                }
        } catch (_: Exception) {
            // تجاهل
        }
    }

    private fun onOcrComplete(visionText: com.google.mlkit.vision.text.Text) {
        val lines = TextDetector.detect(visionText)
        val blocks = TextDetector.groupLines(lines)
            .filter { isRelevantBlock(it) }

        val currentKeys = HashSet<String>()
        var cacheHits = 0
        var inFlight = 0
        for (block in blocks) {
            currentKeys.add(block.key)
            val translated = TranslationCache.get(block.key)
            if (translated != null) {
                cacheHits++
                showBlock(block, translated)
            } else if (isRequestInFlight(block.key)) {
                inFlight++
                // الترجمة قيد التنفيذ بالفعل — سيُعرض عند اكتمالها
            } else {
                dispatchTranslation(block)
            }
        }

        // إزالة الكتل التي لم تعد في الشاشة (مع حماية: لا تُزال إن كانت النتائج فارغة)
        ArabicOverlayManager.retain(currentKeys)

        synchronized(statusLock) {
            overlayStatus = "OCR: ${blocks.size} مجموعة ($cacheHits مخبأة، $inFlight قيد التنفيذ)"
        }
        pushNotificationStatus()
    }

    private fun isRelevantBlock(block: OverlayBlock): Boolean {
        // تجاهل الكتل الصغيرة جداً
        if (block.heightPx < 18 && block.widthPx < 80) return false
        // تجاهل النصوص العربية (جاهزة بالفعل)، والأسطر الرقمية البحتة
        val text = block.text.trim()
        val arabicChars = text.count { it.code in 0x0600..0x06FF || it.code in 0x0750..0x077F }
        val latinOrDigit = text.count { it.isLetterOrDigit() }
        if (latinOrDigit < 2) return false
        if (arabicChars > latinOrDigit * 2) return false
        return true
    }

    private fun dispatchTranslation(block: OverlayBlock) {
        val key = block.key
        synchronized(pendingLock) { pendingTranslations[key] = System.currentTimeMillis() }
        ocrScope?.launch {
            try {
                val translated = Translator.translate(block.text).trim()
                if (translated.isNotBlank() && translated != block.text.trim()) {
                    TranslationCache.put(key, translated)
                    showBlock(block, translated)
                }
            } catch (_: Exception) {
                // تجاهل
            } finally {
                synchronized(pendingLock) { pendingTranslations.remove(key) }
            }
        }
    }

    private fun isRequestInFlight(key: String): Boolean {
        val ts = synchronized(pendingLock) { pendingTranslations[key] } ?: return false
        // إذا تجاوزت الترجمة 15 ثانية، أعد التكرار
        if (System.currentTimeMillis() - ts > 15000) {
            synchronized(pendingLock) { pendingTranslations.remove(key) }
            return false
        }
        return true
    }

    private fun showBlock(block: OverlayBlock, translated: String) {
        handler.post {
            try {
                val ok = ArabicOverlayManager.setBlock(block, translated)
                if (!ok) {
                    android.util.Log.w("OverlayService", "Overlay not shown for: ${block.text.take(60)}")
                }
            } catch (_: Exception) {}
        }
    }

    // ---------- أدوات ----------

    private fun sampleHash(bitmap: Bitmap): Long {
        try {
            var hash = 0L
            val stepX = maxOf(1, bitmap.width / 14)
            val stepY = maxOf(1, bitmap.height / 14)
            for (y in 0 until bitmap.height step stepY) {
                for (x in 0 until bitmap.width step stepX) {
                    val c = bitmap.getPixel(x, y)
                    hash = hash * 31 + c
                }
            }
            return hash
        } catch (_: Exception) {
            return 0L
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
            val status = synchronized(statusLock) { overlayStatus }
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("ArabGame Translate")
                .setContentText(status)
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

    private fun pushNotificationStatus() {
        val now = System.currentTimeMillis()
        if (now - lastNotificationPush < 800L) return
        lastNotificationPush = now
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(1, buildNotification())
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        try { stopCapture() } catch (_: Exception) {}
        try { ArabicOverlayManager.removeAll() } catch (_: Exception) {}
        try { TranslationCache.flush() } catch (_: Exception) {}
        isRunning = false
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
