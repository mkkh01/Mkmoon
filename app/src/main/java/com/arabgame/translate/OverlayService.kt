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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
 * الخدمة الأساسية لالتقاط الشاشة واكتشاف النصوص وترجمتها وعرضها كـ Overlay فوري:
 * MediaProjection → VirtualDisplay → ImageReader (خيط واحد آمن) → FrameDiffDetector
 * → ML Kit OCR → TextDetector → TranslationCache / Translator → ArabicOverlayManager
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
    private val translationSemaphore = Semaphore(3)
    private var recognizer: TextRecognizer? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ocrBusy = AtomicBoolean(false)
    private val cleanCapturePending = AtomicBoolean(false)
    private val forceRefreshRequested = AtomicBoolean(false)
    private val consecutiveEmptyFrames = AtomicInteger(0)
    private val totalTranslatedCount = AtomicInteger(0)
    private val totalCacheHits = AtomicInteger(0)

    private var lastCaptureAttemptMs = 0L
    private var lastNotificationPushMs = 0L
    private var lastCleanCaptureMs = 0L
    private var lastFrameSignature: FrameSignature? = null
    private var cleanRestoreRunnable: Runnable? = null

    private val pendingLock = Any()
    private val pendingTranslations = HashMap<String, Long>()
    private val failedCooldowns = HashMap<String, Long>()

    private val settingsListener: () -> Unit = {
        mainHandler.post {
            try {
                ArabicOverlayManager.applySettingsToActiveOverlays()
                // إذا غيّر المستخدم اللغة، نفرّغ التوقيع ونطلب تحديثاً نظيفاً فوراً
                lastFrameSignature = null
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

        private const val MAX_OCR_LONG_SIDE = 1600
        private const val IN_FLIGHT_TIMEOUT_MS = 18_000L
        private const val FAIL_RETRY_COOLDOWN_MS = 15_000L
        private const val EMPTY_FRAMES_BEFORE_CLEAR = 2
        private const val CLEAN_PULSE_DELAY_MS = 55L
        private const val CLEAN_PULSE_SAFETY_MS = 280L

        @Volatile var isRunning: Boolean = false
            private set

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

        private fun emitStatus(snapshot: ServiceStatusSnapshot) {
            currentStatus = snapshot
            for (l in statusListeners) {
                try { l(snapshot) } catch (_: Exception) {}
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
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
                    lastFrameSignature = null
                    forceRefreshRequested.set(true)
                    publishStatus(ServiceState.RUNNING, "جاري تحديث الترجمة على الشاشة...")
                }
                return START_NOT_STICKY
            }
        }

        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        if (data == null) {
            // على Android 14+ لا يجوز استدعاء startForeground(mediaProjection) دون إذن جديد صالح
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
        }, 180L)
    }

    // ---------- MediaProjection & Capture ----------

    private fun startCapture(resultCode: Int, data: Intent) {
        totalTranslatedCount.set(0)
        totalCacheHits.set(0)
        consecutiveEmptyFrames.set(0)
        lastFrameSignature = null
        lastCaptureAttemptMs = 0L
        lastCleanCaptureMs = 0L
        forceRefreshRequested.set(true)
        ocrBusy.set(false)
        cleanCapturePending.set(false)

        val job = SupervisorJob()
        serviceJob = job
        serviceScope = CoroutineScope(job + Dispatchers.IO)

        // بدء تحميل نموذج ML Kit المحلي في الخلفية دون تعطيل الالتقاط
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

            // **إصلاح حرج لـ Android 14+ (Samsung A34):**
            // يجب تسجيل MediaProjection.Callback قبل استدعاء createVirtualDisplay()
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

            // إلغاء أي نوافذ Accessibility قديمة لتجنب التضارب
            mainHandler.post { ArabicOverlayManager.removeBySource(ArabicOverlayManager.SOURCE_ACC) }

            publishStatus(
                ServiceState.RUNNING,
                "تعمل الآن (${captureWidth}×${captureHeight}) — افتح اللعبة أو أي تطبيق"
            )
            Log.i(TAG, "Capture started successfully: ${captureWidth}x${captureHeight} @${captureDensity}dpi")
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
        lastFrameSignature = null
        forceRefreshRequested.set(true)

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
        val isCleanCapture = cleanCapturePending.get()
        val minInterval = if (isCleanCapture) 0L else TranslatorSettings.captureIntervalMs
        if (!forceRefreshRequested.get() && now - lastCaptureAttemptMs < minInterval) {
            drainReader(reader)
            return
        }
        if (ocrBusy.get()) {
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

        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            Log.w(TAG, "acquireLatestImage error: ${e.message}")
            null
        } ?: return

        val bitmap = try {
            imageToBitmap(image, captureWidth, captureHeight)
        } finally {
            try { image.close() } catch (_: Exception) {}
        } ?: return

        lastCaptureAttemptMs = now

        if (isCleanCapture) {
            // حصلنا على إطار نظيف بعد إخفاء النوافذ لحظياً → نُعيد إظهار النوافذ فوراً
            cleanCapturePending.set(false)
            restoreOverlaysImmediately()
            lastCleanCaptureMs = now
            lastFrameSignature = computeSignature(bitmap)
            runOcrOnBitmap(bitmap)
            return
        }

        val force = forceRefreshRequested.getAndSet(false)
        val sig = computeSignature(bitmap)
        val activeOverlayRects = if (TranslatorSettings.placement == OverlayPlacement.OVER) {
            ArabicOverlayManager.getActiveRects()
        } else {
            emptyList()
        }
        val diff = if (force) {
            FrameDiffResult(FrameChangeKind.SCENE_CHANGE, 1f, 255f, sig.pixels.size)
        } else {
            FrameDiffDetector.compare(lastFrameSignature, sig, activeOverlayRects)
        }

        // إذا لم يتغير المحتوى خارج مناطق الترجمة، نتخطى OCR تماماً للحفاظ على الأداء والبطارية
        if (diff.kind == FrameChangeKind.UNCHANGED) {
            bitmap.recycle()
            return
        }

        // إذا كنا في وضع التغطية المباشرة (OVER) وتوجد نوافذ نشطة،
        // نلتقط إطاراً نظيفاً لحظياً حتى لا يقرأ OCR نص الترجمة العربية فوق النص الأصلي
        val hasOverlays = ArabicOverlayManager.sizeBySource(ArabicOverlayManager.SOURCE_OCR) > 0
        if (TranslatorSettings.placement == OverlayPlacement.OVER &&
            hasOverlays &&
            (force || now - lastCleanCaptureMs >= 950L)
        ) {
            bitmap.recycle()
            requestCleanCapturePulse()
            return
        }

        lastFrameSignature = sig
        runOcrOnBitmap(bitmap)
    }

    private fun requestCleanCapturePulse() {
        if (!cleanCapturePending.compareAndSet(false, true)) return
        // إخفاء لحظي بدون إعادة تخطيط، مع مؤقت أمان لإعادة الإظهار حتى لو توقف الإرسال
        mainHandler.post {
            ArabicOverlayManager.setHiddenForCapture(true)
            cleanRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
            val safety = Runnable {
                cleanCapturePending.set(false)
                ArabicOverlayManager.setHiddenForCapture(false)
            }
            cleanRestoreRunnable = safety
            mainHandler.postDelayed(safety, CLEAN_PULSE_SAFETY_MS)
        }
        // تأخير بسيط ليُنتج الـ compositor إطاراً نظيفاً
        lastCaptureAttemptMs = System.currentTimeMillis() - TranslatorSettings.captureIntervalMs + CLEAN_PULSE_DELAY_MS
    }

    private fun restoreOverlaysImmediately() {
        mainHandler.post {
            cleanRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
            cleanRestoreRunnable = null
            ArabicOverlayManager.setHiddenForCapture(false)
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

        val lines = TextDetector.detect(visionText, ocrW, ocrH, screenW, screenH)
        val blocks = TextDetector.groupLines(lines)
            .filter { TextDetector.isRelevantGameText(it, dstLang) }

        if (blocks.isEmpty()) {
            val empties = consecutiveEmptyFrames.incrementAndGet()
            // إزالة الترجمات القديمة فعلاً عندما يختفي النص الأصلي (بعد إطارين متتاليين لتجنب الوميض)
            if (empties >= EMPTY_FRAMES_BEFORE_CLEAR) {
                ArabicOverlayManager.retainOcr(emptySet())
            }
            publishStatus(
                ServiceState.RUNNING,
                "جاري المراقبة — لا توجد نصوص جديدة",
                detectedBlocks = 0,
                activeOverlays = ArabicOverlayManager.sizeBySource(ArabicOverlayManager.SOURCE_OCR)
            )
            return
        }

        consecutiveEmptyFrames.set(0)
        val currentKeys = HashSet<String>(blocks.size)
        var frameCacheHits = 0
        var frameInFlight = 0
        var frameDispatched = 0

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
                frameDispatched++
                dispatchTranslation(block, srcLang, dstLang)
            }
        }

        ArabicOverlayManager.retainOcr(currentKeys)

        val msg = if (frameDispatched > 0 || frameInFlight > 0) {
            "OCR: ${blocks.size} نص | ترجمة: ${frameDispatched + frameInFlight} | كاش: $frameCacheHits"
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

    private fun dispatchTranslation(block: OverlayBlock, srcLang: String, dstLang: String) {
        val key = block.key
        val scope = serviceScope ?: return
        synchronized(pendingLock) {
            pendingTranslations[key] = System.currentTimeMillis()
        }

        scope.launch {
            try {
                val result = translationSemaphore.withPermit {
                    Translator.translateDetailed(block.text, srcLang, dstLang)
                }
                if (!isRunning) return@launch

                if (result.isSuccess) {
                    val translated = result.translatedText!!
                    TranslationCache.put(srcLang, dstLang, block.text, translated)
                    totalTranslatedCount.incrementAndGet()
                    synchronized(pendingLock) { failedCooldowns.remove(key) }
                    TranslatorSettings.recordHistory(
                        sourceText = block.text,
                        translatedText = translated,
                        sourceLang = srcLang,
                        targetLang = dstLang,
                        engine = result.engine
                    )
                    mainHandler.post {
                        if (isRunning) {
                            ArabicOverlayManager.setBlock(block, translated)
                            publishStatus(
                                ServiceState.RUNNING,
                                "تمت الترجمة عبر ${result.engine}",
                                activeOverlays = ArabicOverlayManager.sizeBySource(ArabicOverlayManager.SOURCE_OCR),
                                lastEngine = result.engine
                            )
                        }
                    }
                } else {
                    synchronized(pendingLock) {
                        failedCooldowns[key] = System.currentTimeMillis()
                    }
                    Log.w(TAG, "Translation failed for '${block.text.take(40)}': ${result.error}")
                    mainHandler.post {
                        if (isRunning) {
                            publishStatus(
                                ServiceState.RUNNING,
                                "تعذّرت ترجمة نص: ${result.error ?: "خطأ شبكة"}",
                                activeOverlays = ArabicOverlayManager.sizeBySource(ArabicOverlayManager.SOURCE_OCR),
                                lastError = result.error
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                synchronized(pendingLock) { failedCooldowns[key] = System.currentTimeMillis() }
                Log.e(TAG, "dispatchTranslation exception: ${e.message}")
            } finally {
                synchronized(pendingLock) { pendingTranslations.remove(key) }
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
                val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
                cropped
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
        cleanCapturePending.set(false)
        cleanRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
        cleanRestoreRunnable = null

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
