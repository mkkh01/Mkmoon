package com.arabgame.translate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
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
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Choreographer
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class ServiceState {
    STOPPED,
    STARTING,
    RUNNING,
    ERROR
}

data class ServiceStatusSnapshot(
    val state: ServiceState,
    val message: String,
    val detectedBlocks: Int = 0,
    val translatedCount: Int = 0,
    val cacheHits: Int = 0,
    val activeOverlays: Int = 0,
    val lastEngine: String = "-",
    val lastError: String? = null
)

/**
 * الخدمة الأساسية لالتقاط الشاشة واكتشاف النصوص وترجمتها وعرضها فوراً.
 *
 * تحسينات الإصدار 2.2 لإصلاح عدم تفاعل التطبيق مع تغيّر الشاشة وضعف الترجمة:
 * - مقارنة Frame-to-Frame متسقة (إطار مع النوافذ مقابل إطار مع النوافذ) لتفادي الإشارات الكاذبة
 *   وكشف الضغطات وتغير النصوص فوراً حتى داخل مناطق الحوارات الشفافة.
 * - مزامنة إخفاء النوافذ اللحظي عبر Choreographer (دورتا vsync) + drained frames قبل التقاط إطار نظيف.
 * - حفظ latestVisibleKeys لمنع ظهور ترجمات قديمة متأخرة بعد تغير الشاشة.
 * - إزالة النوافذ القديمة فوراً عند خلو الإطار النظيف من النصوص.
 * - حفظ pendingRescan عند وصول تغير أثناء انشغال OCR.
 * - إرسال جميع النصوص الجديدة دفعة واحدة (Batch) لتسريع الترجمة ومنع HTTP 429.
 * - رفع MAX_OCR_LONG_SIDE إلى 2400 للحفاظ على حدة النصوص الصغيرة على شاشة Samsung A34.
 */
class OverlayService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var captureWidth = 0
    private var captureHeight = 0
    private var captureDensity = 0

    private var serviceScope: CoroutineScope? = null
    private var serviceJob: Job? = null
    private var recognizer: TextRecognizer? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ocrBusy = AtomicBoolean(false)
    private val pendingRescan = AtomicBoolean(false)
    private val cleanCapturePending = AtomicBoolean(false)
    private val cleanReadyAtMs = AtomicLong(Long.MAX_VALUE)
    private val forceRefreshRequested = AtomicBoolean(false)
    private val awaitingPostRestoreBaseline = AtomicBoolean(false)
    private val postRestoreReadyAtMs = AtomicLong(0L)
    private val totalTranslatedCount = AtomicInteger(0)
    private val totalCacheHits = AtomicInteger(0)

    private var lastCaptureAttemptMs = 0L
    private var lastNotificationPushMs = 0L
    private var lastCleanCaptureMs = 0L
    private var lastObservedSignature: FrameSignature? = null
    private var cleanRestoreRunnable: Runnable? = null

    private val visibleKeysLock = Any()
    private var latestVisibleKeys: Set<String> = emptySet()

    private val pendingLock = Any()
    private val pendingTranslations = HashMap<String, Long>()
    private val failedCooldowns = HashMap<String, Long>()

    private val settingsListener: () -> Unit = {
        mainHandler.post {
            try {
                ArabicOverlayManager.applySettingsToActiveOverlays()
                lastObservedSignature = null
                forceRefreshRequested.set(true)
                Translator.ensureModel(TranslatorSettings.sourceLang, TranslatorSettings.targetLang)
            } catch (_: Exception) {}
        }
    }

    companion object {
        private const val TAG = "OverlayService"
        private const val NOTIF_ID = 1001
        const val CHANNEL_ID = "screen_translator_overlay"
        const val ACTION_START = "com.arabgame.translate.ACTION_START"
        const val ACTION_STOP = "com.arabgame.translate.ACTION_STOP"
        const val ACTION_REFRESH = "com.arabgame.translate.ACTION_REFRESH"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"

        private const val MAX_OCR_LONG_SIDE = 2400
        private const val IN_FLIGHT_TIMEOUT_MS = 15_000L
        private const val FAIL_RETRY_COOLDOWN_MS = 6_000L
        private const val CLEAN_PULSE_SAFETY_MS = 650L
        private const val CLEAN_PULSE_COOLDOWN_MS = 450L
        private const val POST_RESTORE_SETTLE_MS = 140L

        @Volatile var isRunning: Boolean = false
            private set

        @Volatile private var activeInstance: OverlayService? = null

        @Volatile var currentStatus: ServiceStatusSnapshot =
            ServiceStatusSnapshot(ServiceState.STOPPED, "الخدمة متوقفة")
            private set

        private val statusListeners = CopyOnWriteArraySet<(ServiceStatusSnapshot) -> Unit>()

        fun addStatusListener(listener: (ServiceStatusSnapshot) -> Unit) {
            statusListeners.add(listener)
        }

        fun removeStatusListener(listener: (ServiceStatusSnapshot) -> Unit) {
            statusListeners.remove(listener)
        }

        /**
         * إشعار اختياري من خدمة إمكانية الوصول عند حدوث ضغطة أو تغير نافذة لتسريع التفاعل.
         */
        fun notifyScreenInteraction() {
            val svc = activeInstance ?: return
            if (!isRunning) return
            svc.triggerFastRescan()
        }

        private fun emitStatus(snapshot: ServiceStatusSnapshot) {
            currentStatus = snapshot
            for (l in statusListeners) {
                try { l(snapshot) } catch (_: Exception) {}
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        TranslatorSettings.init(this)
        TranslationCache.init(this)
        ArabicOverlayManager.init(this)
        TranslatorSettings.addSettingsListener(settingsListener)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAllAndFinish("تم إيقاف خدمة الترجمة")
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                if (isRunning) {
                    triggerFastRescan()
                    publishStatus(ServiceState.RUNNING, "جاري تحديث الترجمة على الشاشة...")
                }
                return START_NOT_STICKY
            }
        }

        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        if (data == null) {
            Log.w(TAG, "onStartCommand called without MediaProjection consent intent")
            publishStatus(
                ServiceState.ERROR,
                "يلزم منح إذن التقاط الشاشة لبدء الخدمة",
                lastError = "Missing MediaProjection intent"
            )
            stopSelf()
            return START_NOT_STICKY
        }

        publishStatus(ServiceState.STARTING, "جاري بدء خدمة التقاط الشاشة...")
        if (!startForegroundSafely()) {
            stopSelf()
            return START_NOT_STICKY
        }

        stopCapture()
        startCapture(resultCode, data)
        return START_NOT_STICKY
    }

    private fun startForegroundSafely(): Boolean {
        return try {
            val notification = buildNotification(currentStatus.message)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed: ${e.message}", e)
            publishStatus(
                ServiceState.ERROR,
                "تعذّر تشغيل الخدمة في الخلفية: ${e.message}",
                lastError = e.message
            )
            false
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isRunning || mediaProjection == null) return
        val handler = captureHandler ?: return
        handler.postDelayed({
            try {
                checkAndResizeVirtualDisplay()
            } catch (e: Exception) {
                Log.w(TAG, "Resize after rotation failed: ${e.message}")
            }
        }, 160L)
    }

    private fun triggerFastRescan() {
        lastObservedSignature = null
        forceRefreshRequested.set(true)
        if (ocrBusy.get()) {
            pendingRescan.set(true)
        } else {
            lastCaptureAttemptMs = 0L
        }
    }

    // ---------- MediaProjection & Capture ----------

    private fun startCapture(resultCode: Int, data: Intent) {
        totalTranslatedCount.set(0)
        totalCacheHits.set(0)
        lastObservedSignature = null
        lastCaptureAttemptMs = 0L
        lastCleanCaptureMs = 0L
        forceRefreshRequested.set(true)
        pendingRescan.set(false)
        ocrBusy.set(false)
        cleanCapturePending.set(false)
        cleanReadyAtMs.set(Long.MAX_VALUE)
        awaitingPostRestoreBaseline.set(false)
        synchronized(visibleKeysLock) { latestVisibleKeys = emptySet() }

        val job = SupervisorJob()
        serviceJob = job
        serviceScope = CoroutineScope(job + Dispatchers.IO)

        Translator.ensureModel(TranslatorSettings.sourceLang, TranslatorSettings.targetLang)

        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(resultCode, data)
            if (projection == null) {
                publishStatus(
                    ServiceState.ERROR,
                    "فشل الحصول على MediaProjection",
                    lastError = "getMediaProjection returned null"
                )
                stopSelf()
                return
            }
            mediaProjection = projection

            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "MediaProjection stopped by system/user")
                    mainHandler.post {
                        stopAllAndFinish("تم إيقاف التقاط الشاشة")
                    }
                }
            }
            projectionCallback = callback
            projection.registerCallback(callback, mainHandler)

            val thread = HandlerThread("ScreenCaptureThread").apply { start() }
            captureThread = thread
            val handler = Handler(thread.looper)
            captureHandler = handler

            val metrics = getRealDisplayMetrics()
            captureWidth = metrics.first
            captureHeight = metrics.second
            captureDensity = metrics.third

            val reader = createConfiguredImageReader(captureWidth, captureHeight, handler)
            imageReader = reader

            val vd = projection.createVirtualDisplay(
                "ScreenTranslatorCapture",
                captureWidth,
                captureHeight,
                captureDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
            if (vd == null) {
                publishStatus(
                    ServiceState.ERROR,
                    "فشل إنشاء VirtualDisplay لالتقاط الشاشة",
                    lastError = "createVirtualDisplay returned null"
                )
                stopCapture()
                stopSelf()
                return
            }
            virtualDisplay = vd
            isRunning = true

            mainHandler.post { ArabicOverlayManager.removeBySource(ArabicOverlayManager.SOURCE_ACC) }

            publishStatus(
                ServiceState.RUNNING,
                "تعمل الآن (${captureWidth}×${captureHeight}) — افتح اللعبة أو أي تطبيق"
            )
            Log.i(TAG, "Capture started: ${captureWidth}x${captureHeight} @${captureDensity}dpi")
        } catch (e: Exception) {
            Log.e(TAG, "startCapture failed: ${e.message}", e)
            publishStatus(
                ServiceState.ERROR,
                "فشل بدء التقاط الشاشة: ${e.message}",
                lastError = e.message
            )
            stopCapture()
            stopSelf()
        }
    }

    private fun createConfiguredImageReader(width: Int, height: Int, handler: Handler): ImageReader {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ imgReader ->
            onImageAvailableSingleThread(imgReader)
        }, handler)
        return reader
    }

    private fun checkAndResizeVirtualDisplay() {
        val vd = virtualDisplay ?: return
        val handler = captureHandler ?: return
        val (newW, newH, newD) = getRealDisplayMetrics()
        if (newW <= 0 || newH <= 0) return
        if (newW == captureWidth && newH == captureHeight) return

        Log.i(TAG, "Screen resized: ${captureWidth}x${captureHeight} -> ${newW}x${newH}")
        val oldReader = imageReader
        val newReader = createConfiguredImageReader(newW, newH, handler)
        imageReader = newReader
        captureWidth = newW
        captureHeight = newH
        captureDensity = newD
        lastObservedSignature = null
        forceRefreshRequested.set(true)
        synchronized(visibleKeysLock) { latestVisibleKeys = emptySet() }

        mainHandler.post { ArabicOverlayManager.removeBySource(ArabicOverlayManager.SOURCE_OCR) }

        vd.resize(newW, newH, newD)
        vd.setSurface(newReader.surface)
        try { oldReader?.close() } catch (_: Exception) {}
    }

    private fun onImageAvailableSingleThread(reader: ImageReader) {
        if (!isRunning) {
            drainReader(reader)
            return
        }

        val now = System.currentTimeMillis()

        // 1) حالة انتظار إطار نظيف بعد إخفاء النوافذ لحظياً
        if (cleanCapturePending.get()) {
            val readyAt = cleanReadyAtMs.get()
            if (now < readyAt) {
                // تجاهل الإطارات القديمة الملتقطة قبل إخفاء النوافذ
                drainReader(reader)
                return
            }
            if (ocrBusy.get()) {
                drainReader(reader)
                return
            }
            val cleanImage = safeAcquireLatest(reader) ?: return
            val cleanBitmap = try {
                imageToBitmap(cleanImage, captureWidth, captureHeight)
            } finally {
                try { cleanImage.close() } catch (_: Exception) {}
            } ?: return

            cleanCapturePending.set(false)
            cleanReadyAtMs.set(Long.MAX_VALUE)
            restoreOverlaysAndArmBaseline()
            lastCleanCaptureMs = now
            lastCaptureAttemptMs = now
            runOcrOnBitmap(cleanBitmap)
            return
        }

        // 2) حالة التقاط خط الأساس (DIRTY baseline) بعد إعادة إظهار النوافذ حتى تكون المقارنة التالية متطابقة
        if (awaitingPostRestoreBaseline.get() && now >= postRestoreReadyAtMs.get()) {
            val baseImg = safeAcquireLatest(reader) ?: return
            val baseBitmap = try {
                imageToBitmap(baseImg, captureWidth, captureHeight)
            } finally {
                try { baseImg.close() } catch (_: Exception) {}
            } ?: return
            lastObservedSignature = computeSignature(baseBitmap)
            baseBitmap.recycle()
            awaitingPostRestoreBaseline.set(false)
            return
        }

        val minInterval = TranslatorSettings.captureIntervalMs
        if (!forceRefreshRequested.get() && !pendingRescan.get() && now - lastCaptureAttemptMs < minInterval) {
            drainReader(reader)
            return
        }
        if (ocrBusy.get()) {
            // لا نضيع حدث التغير — نسجل pendingRescan ليُنفذ فور انتهاء OCR الحالي
            drainReader(reader)
            return
        }

        // التأكد من عدم تغير الاتجاه (عمودي ↔ أفقي)
        val (curW, curH, _) = getRealDisplayMetrics()
        if (curW > 0 && curH > 0 && (curW != captureWidth || curH != captureHeight)) {
            drainReader(reader)
            try { checkAndResizeVirtualDisplay() } catch (_: Exception) {}
            return
        }

        val image = safeAcquireLatest(reader) ?: return
        val bitmap = try {
            imageToBitmap(image, captureWidth, captureHeight)
        } finally {
            try { image.close() } catch (_: Exception) {}
        } ?: return

        lastCaptureAttemptMs = now

        val force = forceRefreshRequested.getAndSet(false) || pendingRescan.getAndSet(false)
        val sig = computeSignature(bitmap)
        val hasOverlays = ArabicOverlayManager.sizeBySource(ArabicOverlayManager.SOURCE_OCR) > 0
        val overlayRects = if (TranslatorSettings.placement == OverlayPlacement.OVER && hasOverlays) {
            ArabicOverlayManager.getActiveRects()
        } else {
            emptyList()
        }

        // مقارنة الإطار الحالي بآخر إطار مرجعي بنفس حالة النوافذ (DIRTY vs DIRTY)
        // مع السماح بكشف التغير الواضح داخل النوافذ الشفافة عند تبدّل نص في نفس المكان
        val diff = if (force) {
            FrameDiffResult(FrameChangeKind.SCENE_CHANGE, 1f, 255f, sig.pixels.size)
        } else {
            FrameDiffDetector.compare(
                previous = lastObservedSignature,
                current = sig,
                maskedRects = overlayRects,
                detectInsideMaskChange = (TranslatorSettings.placement == OverlayPlacement.OVER && hasOverlays)
            )
        }

        if (diff.kind == FrameChangeKind.UNCHANGED) {
            bitmap.recycle()
            return
        }

        // حفظ التوقيع الجديد فوراً حتى نتابع أي تغير لاحق بسلاسة
        lastObservedSignature = sig

        // في وضع OVER ومع وجود نوافذ نشطة: نلتقط إطاراً نظيفاً حقيقياً (بعد دورتي vsync)
        // حتى لا يقرأ OCR الترجمة العربية فوق النص الأصلي
        if (TranslatorSettings.placement == OverlayPlacement.OVER &&
            hasOverlays &&
            (force || now - lastCleanCaptureMs >= CLEAN_PULSE_COOLDOWN_MS)
        ) {
            bitmap.recycle()
            requestCleanCapturePulse()
            return
        }

        runOcrOnBitmap(bitmap)
    }

    private fun requestCleanCapturePulse() {
        if (!cleanCapturePending.compareAndSet(false, true)) return
        cleanReadyAtMs.set(Long.MAX_VALUE)
        mainHandler.post {
            try {
                ArabicOverlayManager.setHiddenForCapture(true)
                // انتظار دورتي vsync لضمان أن SurfaceFlinger رسم الإطار فعلاً دون نوافذ
                Choreographer.getInstance().postFrameCallback {
                    Choreographer.getInstance().postFrameCallback {
                        if (cleanCapturePending.get()) {
                            cleanReadyAtMs.set(System.currentTimeMillis() + 28L)
                        }
                    }
                }
                cleanRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
                val safety = Runnable {
                    if (cleanCapturePending.compareAndSet(true, false)) {
                        cleanReadyAtMs.set(Long.MAX_VALUE)
                        restoreOverlaysAndArmBaseline()
                        Log.w(TAG, "Clean capture pulse timed out — overlays restored")
                    }
                }
                cleanRestoreRunnable = safety
                mainHandler.postDelayed(safety, CLEAN_PULSE_SAFETY_MS)
            } catch (_: Exception) {
                cleanCapturePending.set(false)
                cleanReadyAtMs.set(Long.MAX_VALUE)
                ArabicOverlayManager.setHiddenForCapture(false)
            }
        }
    }

    private fun restoreOverlaysAndArmBaseline() {
        mainHandler.post {
            cleanRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
            cleanRestoreRunnable = null
            ArabicOverlayManager.setHiddenForCapture(false)
            postRestoreReadyAtMs.set(System.currentTimeMillis() + POST_RESTORE_SETTLE_MS)
            awaitingPostRestoreBaseline.set(true)
        }
    }

    private fun safeAcquireLatest(reader: ImageReader): Image? {
        return try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            Log.w(TAG, "acquireLatestImage error: ${e.message}")
            null
        }
    }

    private fun drainReader(reader: ImageReader) {
        try {
            reader.acquireLatestImage()?.close()
        } catch (_: Exception) {}
    }

    private fun computeSignature(bitmap: Bitmap): FrameSignature {
        return FrameDiffDetector.sampleSignature(bitmap.width, bitmap.height) { x, y ->
            bitmap.getPixel(x, y)
        }
    }

    private fun runOcrOnBitmap(rawBitmap: Bitmap) {
        if (!ocrBusy.compareAndSet(false, true)) {
            rawBitmap.recycle()
            pendingRescan.set(true)
            return
        }

        val srcScreenW = rawBitmap.width
        val srcScreenH = rawBitmap.height
        val ocrBitmap = maybeScaleForOcr(rawBitmap)
        val ownsScaled = ocrBitmap !== rawBitmap
        if (ownsScaled) {
            rawBitmap.recycle()
        }

        try {
            val client = getRecognizer()
            val input = InputImage.fromBitmap(ocrBitmap, 0)
            client.process(input)
                .addOnSuccessListener { visionText ->
                    val ocrW = ocrBitmap.width
                    val ocrH = ocrBitmap.height
                    try { ocrBitmap.recycle() } catch (_: Exception) {}
                    ocrBusy.set(false)
                    mainHandler.post {
                        try {
                            onOcrComplete(visionText, ocrW, ocrH, srcScreenW, srcScreenH)
                        } catch (e: Exception) {
                            Log.e(TAG, "onOcrComplete error: ${e.message}", e)
                        }
                    }
                }
                .addOnFailureListener { e ->
                    try { ocrBitmap.recycle() } catch (_: Exception) {}
                    ocrBusy.set(false)
                    Log.e(TAG, "OCR failed: ${e.message}")
                    publishStatus(
                        ServiceState.RUNNING,
                        "فشل OCR: ${e.message ?: "خطأ غير معروف"}",
                        activeOverlays = ArabicOverlayManager.sizeBySource(ArabicOverlayManager.SOURCE_OCR),
                        lastError = "OCR: ${e.message}"
                    )
                }
        } catch (e: Exception) {
            try { ocrBitmap.recycle() } catch (_: Exception) {}
            ocrBusy.set(false)
            Log.e(TAG, "runOcrOnBitmap error: ${e.message}")
        }
    }

    private fun maybeScaleForOcr(bitmap: Bitmap): Bitmap {
        val longSide = maxOf(bitmap.width, bitmap.height)
        if (longSide <= MAX_OCR_LONG_SIDE) return bitmap
        val scale = MAX_OCR_LONG_SIDE.toFloat() / longSide.toFloat()
        val newW = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val newH = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return try {
            Bitmap.createScaledBitmap(bitmap, newW, newH, true)
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun onOcrComplete(
        visionText: Text,
        ocrW: Int,
        ocrH: Int,
        screenW: Int,
        screenH: Int
    ) {
        if (!isRunning) return

        val srcLang = TranslatorSettings.sourceLang
        val dstLang = TranslatorSettings.targetLang
        val engineMode = TranslatorSettings.engineMode

        val lines = TextDetector.detect(visionText, ocrW, ocrH, screenW, screenH)
        val blocks = TextDetector.groupLines(lines)
            .filter { TextDetector.isRelevantGameText(it, dstLang) }

        if (blocks.isEmpty()) {
            // **إصلاح رئيسي:** عند خلو الإطار النظيف من النصوص نزيل النوافذ القديمة فوراً
            // بدلاً من انتظار إطار آخر قد لا يأتي أبداً على شاشة ثابتة!
            synchronized(visibleKeysLock) { latestVisibleKeys = emptySet() }
            ArabicOverlayManager.retainOcr(emptySet())
            postRestoreReadyAtMs.set(System.currentTimeMillis() + POST_RESTORE_SETTLE_MS)
            awaitingPostRestoreBaseline.set(true)
            publishStatus(
                ServiceState.RUNNING,
                "جاري المراقبة — لا توجد نصوص أجنبية على الشاشة",
                detectedBlocks = 0,
                activeOverlays = 0
            )
            return
        }

        val currentKeys = HashSet<String>(blocks.size)
        val toTranslate = ArrayList<OverlayBlock>()
        var frameCacheHits = 0
        var frameInFlight = 0

        for (block in blocks) {
            currentKeys.add(block.key)
            val cached = TranslationCache.get(srcLang, dstLang, block.text)
            if (cached != null) {
                frameCacheHits++
                totalCacheHits.incrementAndGet()
                ArabicOverlayManager.setBlock(block, cached)
            } else if (isRequestInFlight(block.key)) {
                frameInFlight++
            } else if (!isInFailureCooldown(block.key)) {
                toTranslate.add(block)
            }
        }

        synchronized(visibleKeysLock) { latestVisibleKeys = currentKeys }
        ArabicOverlayManager.retainOcr(currentKeys)

        if (toTranslate.isNotEmpty()) {
            dispatchBatchTranslation(toTranslate, srcLang, dstLang, engineMode)
        } else {
            // إعادة ضبط خط الأساس بعد تحديث النوافذ من الكاش
            postRestoreReadyAtMs.set(System.currentTimeMillis() + POST_RESTORE_SETTLE_MS)
            awaitingPostRestoreBaseline.set(true)
        }

        val msg = if (toTranslate.isNotEmpty() || frameInFlight > 0) {
            "OCR: ${blocks.size} نص | ترجمة: ${toTranslate.size + frameInFlight} | كاش: $frameCacheHits"
        } else {
            "مترجم: ${blocks.size} نص على الشاشة (كاش: $frameCacheHits)"
        }
        publishStatus(
            ServiceState.RUNNING,
            msg,
            detectedBlocks = blocks.size,
            activeOverlays = ArabicOverlayManager.sizeBySource(ArabicOverlayManager.SOURCE_OCR)
        )
    }

    private fun dispatchBatchTranslation(
        blocks: List<OverlayBlock>,
        srcLang: String,
        dstLang: String,
        engineMode: EngineMode
    ) {
        val scope = serviceScope ?: return
        val now = System.currentTimeMillis()
        synchronized(pendingLock) {
            for (b in blocks) {
                pendingTranslations[b.key] = now
            }
        }

        scope.launch {
            try {
                val texts = blocks.map { it.text }
                val batchResults = Translator.translateBatch(texts, srcLang, dstLang, engineMode)
                if (!isRunning) return@launch

                var lastSuccessEngine: String? = null
                var lastErr: String? = null
                val toShow = ArrayList<Pair<OverlayBlock, String>>()

                for (block in blocks) {
                    val res = batchResults[block.text]
                    if (res != null && res.isSuccess) {
                        val translated = res.translatedText!!
                        TranslationCache.put(srcLang, dstLang, block.text, translated)
                        totalTranslatedCount.incrementAndGet()
                        synchronized(pendingLock) { failedCooldowns.remove(block.key) }
                        lastSuccessEngine = res.engine
                        TranslatorSettings.recordHistory(
                            sourceText = block.text,
                            translatedText = translated,
                            sourceLang = srcLang,
                            targetLang = dstLang,
                            engine = res.engine
                        )
                        toShow.add(block to translated)
                    } else {
                        synchronized(pendingLock) {
                            failedCooldowns[block.key] = System.currentTimeMillis()
                        }
                        lastErr = res?.error ?: "فشلت الترجمة"
                        Log.w(TAG, "Failed '${block.text.take(40)}': $lastErr")
                    }
                }

                mainHandler.post {
                    if (!isRunning) return@post
                    val currentVisible = synchronized(visibleKeysLock) { latestVisibleKeys }
                    var shownAny = false
                    for ((block, translated) in toShow) {
                        // **إصلاح رئيسي:** عدم إظهار ترجمة متأخرة لنص اختفى بالفعل من الشاشة!
                        if (block.key in currentVisible) {
                            ArabicOverlayManager.setBlock(block, translated)
                            shownAny = true
                        }
                    }
                    if (shownAny) {
                        postRestoreReadyAtMs.set(System.currentTimeMillis() + POST_RESTORE_SETTLE_MS)
                        awaitingPostRestoreBaseline.set(true)
                    }
                    publishStatus(
                        ServiceState.RUNNING,
                        if (lastSuccessEngine != null) {
                            "تمت ترجمة ${toShow.size} نص عبر $lastSuccessEngine"
                        } else {
                            "تعذّرت ترجمة بعض النصوص: ${lastErr ?: "خطأ شبكة"}"
                        },
                        activeOverlays = ArabicOverlayManager.sizeBySource(ArabicOverlayManager.SOURCE_OCR),
                        lastEngine = lastSuccessEngine ?: currentStatus.lastEngine,
                        lastError = if (lastSuccessEngine == null) lastErr else null
                    )
                }
            } catch (e: Exception) {
                synchronized(pendingLock) {
                    val ts = System.currentTimeMillis()
                    for (b in blocks) failedCooldowns[b.key] = ts
                }
                Log.e(TAG, "dispatchBatchTranslation error: ${e.message}")
            } finally {
                synchronized(pendingLock) {
                    for (b in blocks) pendingTranslations.remove(b.key)
                }
            }
        }
    }

    private fun isRequestInFlight(key: String): Boolean {
        synchronized(pendingLock) {
            val ts = pendingTranslations[key] ?: return false
            if (System.currentTimeMillis() - ts > IN_FLIGHT_TIMEOUT_MS) {
                pendingTranslations.remove(key)
                return false
            }
            return true
        }
    }

    private fun isInFailureCooldown(key: String): Boolean {
        synchronized(pendingLock) {
            val ts = failedCooldowns[key] ?: return false
            if (System.currentTimeMillis() - ts > FAIL_RETRY_COOLDOWN_MS) {
                failedCooldowns.remove(key)
                return false
            }
            return true
        }
    }

    // ---------- Helpers ----------

    private fun getRecognizer(): TextRecognizer {
        if (recognizer == null) {
            recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
        return recognizer!!
    }

    private fun getRealDisplayMetrics(): Triple<Int, Int, Int> {
        return try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val dpi = resources.displayMetrics.densityDpi.coerceAtLeast(160)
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
            Log.e(TAG, "imageToBitmap failed: ${e.message}")
            null
        } finally {
            try { padded?.recycle() } catch (_: Exception) {}
        }
    }

    private fun stopCapture() {
        isRunning = false
        ocrBusy.set(false)
        pendingRescan.set(false)
        cleanCapturePending.set(false)
        cleanReadyAtMs.set(Long.MAX_VALUE)
        awaitingPostRestoreBaseline.set(false)
        cleanRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
        cleanRestoreRunnable = null
        synchronized(visibleKeysLock) { latestVisibleKeys = emptySet() }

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

        try { serviceJob?.cancel() } catch (_: Exception) {}
        try { serviceScope?.cancel() } catch (_: Exception) {}
        serviceJob = null
        serviceScope = null

        try { recognizer?.close() } catch (_: Exception) {}
        recognizer = null

        synchronized(pendingLock) {
            pendingTranslations.clear()
            failedCooldowns.clear()
        }
    }

    private fun stopAllAndFinish(message: String) {
        stopCapture()
        ArabicOverlayManager.removeAll()
        TranslationCache.flush()
        publishStatus(ServiceState.STOPPED, message, activeOverlays = 0)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {}
        stopSelf()
    }

    // ---------- Notifications & Status ----------

    private fun publishStatus(
        state: ServiceState,
        message: String,
        detectedBlocks: Int = currentStatus.detectedBlocks,
        activeOverlays: Int = currentStatus.activeOverlays,
        lastEngine: String = currentStatus.lastEngine,
        lastError: String? = null
    ) {
        val snapshot = ServiceStatusSnapshot(
            state = state,
            message = message,
            detectedBlocks = detectedBlocks,
            translatedCount = totalTranslatedCount.get(),
            cacheHits = totalCacheHits.get(),
            activeOverlays = activeOverlays,
            lastEngine = lastEngine,
            lastError = lastError
        )
        emitStatus(snapshot)
        if (state == ServiceState.RUNNING || state == ServiceState.STARTING) {
            pushNotificationStatus(message)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val chan = NotificationChannel(
                    CHANNEL_ID,
                    "Screen Translator",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "حالة خدمة الترجمة الفورية للشاشة"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(chan)
            } catch (_: Exception) {}
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val openPi = PendingIntent.getActivity(this, 0, openAppIntent, piFlags)

        val stopIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags)

        val refreshIntent = Intent(this, OverlayService::class.java).apply { action = ACTION_REFRESH }
        val refreshPi = PendingIntent.getService(this, 2, refreshIntent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Screen Translator")
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_notification)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(0, "تحديث", refreshPi)
            .addAction(0, "إيقاف", stopPi)
            .build()
    }

    private fun pushNotificationStatus(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastNotificationPushMs < 900L) return
        lastNotificationPushMs = now
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(message))
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        TranslatorSettings.removeSettingsListener(settingsListener)
        stopCapture()
        ArabicOverlayManager.removeAll()
        TranslationCache.flush()
        if (currentStatus.state != ServiceState.ERROR && currentStatus.state != ServiceState.STOPPED) {
            emitStatus(ServiceStatusSnapshot(ServiceState.STOPPED, "الخدمة متوقفة"))
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
