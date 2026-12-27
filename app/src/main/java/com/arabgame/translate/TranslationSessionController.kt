package com.arabgame.translate

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
 * متحكم جلسة الترجمة: ينسق جميع المكونات ويُدير دورة الحياة بالكامل.
 *
 * المكونات: ScreenCaptureManager ← FrameDiffDetector ← OcrProcessingEngine ←
 * TextDetector ← OcrResultProcessor (يتكون من TextFilteringEngine + TextTrackingManager + الكاش)
 * ← TranslationManager ← OverlayManager.
 *
 * ميزات الأداء: معدل فحص متكيف (سريع عند التغيّر، بطيء عند السكون)، عدم تحليل كل إطار،
 * أولوية للتغيرات، عدم تراكم مهام OCR/الترجمة، استخدام أحدث نتيجة صالحة.
 */
class TranslationSessionController(
    private val context: Context,
    private val statusListener: (ServiceStatusSnapshot) -> Unit
) {

    private val tag = "SessionController"
    private val mainHandler = Handler(Looper.getMainLooper())

    private val capture = ScreenCaptureManager(context)
    private val ocrEngine = OcrProcessingEngine()
    private val tracking = TextTrackingManager()
    private val processor = OcrResultProcessor(tracking)

    /**
     * نطاق العمليات: يُنشأ عند البدء ويُعاد إنشاؤه عند كل بدء جديد، لأن
     * [stopInternal] يُلقيه. إذا بقي cancelled بعد الإيقاف، لا تعمل إعادة التشغيل.
     */
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private var translation: TranslationManager = TranslationManager(scope) { texts, src, tgt, mode ->
        Translator.translateBatch(texts, src, tgt, mode)
    }

    private val isRunning = AtomicBoolean(false)
    private val forceOcrNext = AtomicBoolean(false)
    private var pulsePending = false
    private var pulseRestoreRunnable: Runnable? = null
    /** مهمة جدولة تطلب الإطار التالي في الوقت المحسوب (تُحافظ على استمرار الحلقة). */
    private var captureSchedulerRunnable: Runnable? = null

    private var lastSignature: FrameSignature? = null
    private var nextCaptureAtMs = 0L
    private var lastIdleOcrMs = 0L
    private var confirmRescanAtMs = 0L
    private var lastOcrAtMs = 0L

    private val totalTranslated = AtomicInteger(0)
    private val totalCacheHits = AtomicInteger(0)
    @Volatile private var lastEngine: String = "-"
    @Volatile private var lastError: String? = null
    @Volatile private var detectedBlocks: Int = 0

    @Volatile private var currentStatus: ServiceStatusSnapshot =
        ServiceStatusSnapshot(ServiceState.STOPPED, "الخدمة متوقفة")

    private var statusBarHeightPx: Int = 0
    private var housekeeperJob: kotlinx.coroutines.Job? = null

    init {
        capture.onFrame = ::onFrame
        capture.onStopped = ::onCaptureStopped
    }

    // ---------------- دورة الحياة ----------------

    fun start(resultCode: Int, data: android.content.Intent) {
        stopInternal("")
        // إعادة إنشاء نطاق العمليات: الإيقاف ألقى النطاق القديم، فلا تُستخدم مهمات
        // من بدء سابق ولا يُعاد تشغيلها تلقائياً.
        try { scope.cancel() } catch (_: Exception) {}
        scope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        // إعادة إنشاء مدير الترجمة على النطاق الجديد (يحتفظ القديم بنطاق مُلغى).
        translation = TranslationManager(scope) { texts, src, tgt, mode ->
            Translator.translateBatch(texts, src, tgt, mode)
        }
        lastSignature = null
        lastIdleOcrMs = 0L
        totalTranslated.set(0)
        totalCacheHits.set(0)
        lastEngine = "-"
        lastError = null
        detectedBlocks = 0
        forceOcrNext.set(true)

        statusBarHeightPx = try {
            val res = context.resources
            val id = res.getIdentifier("status_bar_height", "dimen", "android")
            if (id > 0) res.getDimensionPixelSize(id) else 0
        } catch (_: Exception) {
            0
        }

        Translator.ensureModel(TranslatorSettings.sourceLang, TranslatorSettings.targetLang)
        publishStatus(ServiceState.STARTING, "جاري بدء خدمة التقاط الشاشة...")

        val ok = capture.start(resultCode, data)
        if (!ok) {
            publishStatus(
                ServiceState.ERROR,
                "فشل بدء التقاط الشاشة",
                lastError = "createVirtualDisplay failed"
            )
            return
        }
        isRunning.set(true)
        startHousekeeper()
        publishStatus(
            ServiceState.RUNNING,
            "تعمل الآن (${capture.captureWidth}×${capture.captureHeight}) — افتح اللعبة أو أي تطبيق"
        )
        // إطلاق الدورة الأولى: بدون طلب الإطار الأول لا تُعالج أي إطار لاحقاً.
        capture.requestFrame()
        Log.i(tag, "Session started")
    }

    /**
     * إيقاف كامل وموثوق: إيقاف الالتقاط، OCR، طلبات الترجمة المعلقة، المهام الخلفية،
     * إزالة جميع الصناديق، تحرير الموارد، ولا إعادة تشغيل تلقائية.
     */
    fun stop(reason: String) {
        stopInternal(reason)
    }

    private fun stopInternal(reason: String) {
        if (!isRunning.getAndSet(false)) {
            // تنظيف أي بقايا حتى لو لم يكن يعمل
        }
        translation.cancelAll()
        try { scope.cancel() } catch (_: Exception) {}
        capture.stop()
        ocrEngine.close()
        OverlayManager.removeAll()
        tracking.clear()
        TranslationCacheManager.flush()
        lastSignature = null
        pulsePending = false
        pulseRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
        pulseRestoreRunnable = null
        captureSchedulerRunnable?.let { mainHandler.removeCallbacks(it) }
        captureSchedulerRunnable = null
        nextCaptureAtMs = 0L
        lastIdleOcrMs = 0L
        housekeeperJob?.let { try { it.cancel() } catch (_: Exception) {} }
        housekeeperJob = null
        if (reason.isNotBlank()) {
            publishStatus(ServiceState.STOPPED, reason, activeOverlays = 0)
        } else {
            currentStatus = ServiceStatusSnapshot(ServiceState.STOPPED, "الخدمة متوقفة", activeOverlays = 0)
            statusListener(currentStatus)
        }
        Log.i(tag, "Session stopped")
    }

    fun refresh() {
        if (!isRunning.get()) return
        forceOcrNext.set(true)
        capture.requestFrame()
    }

    /** إشعار بتفاعل على الشاشة (ضغطة/تغير نافذة) → فحص فوري. */
    fun notifyInteraction() {
        if (!isRunning.get()) return
        forceOcrNext.set(true)
        capture.requestFrame()
    }

    fun onConfigurationChanged() {
        capture.onConfigurationChanged()
        if (isRunning.get()) {
            lastSignature = null
            forceOcrNext.set(true)
            capture.requestFrame()
        }
    }

    // ---------------- استقبال الإطارات ----------------

    private fun onFrame(bitmap: android.graphics.Bitmap) {
        if (!isRunning.get()) {
            try { bitmap.recycle() } catch (_: Exception) {}
            return
        }
        val now = System.currentTimeMillis()

        // إطار نظيف لالتقاط OCR (بعد إخفاء النوافذ)
        if (pulsePending) {
            handlePulseFrame(bitmap)
            return
        }

        if (now < nextCaptureAtMs) {
            try { bitmap.recycle() } catch (_: Exception) {}
            // إطار وصل قبل انتهاء فترة التنظيم: أُعيد جدولة الطلب لضمان
            // استمرار الحلقة (لا تموت إذا وصل إطار مبكراً).
            val wait = nextCaptureAtMs - now
            captureSchedulerRunnable?.let { mainHandler.removeCallbacks(it) }
            val runnable = Runnable {
                if (isRunning.get()) capture.requestFrame()
            }
            captureSchedulerRunnable = runnable
            mainHandler.postDelayed(runnable, wait)
            return
        }

        val signature = computeSignature(bitmap)
        val rects = OverlayManager.getActiveRects()
        val hasOverlays = OverlayManager.sizeBySource(OverlayManager.SOURCE_OCR) > 0
        val detectInside = TranslatorSettings.placement == OverlayPlacement.OVER && hasOverlays

        val diff = FrameDiffDetector.compare(
            previous = lastSignature,
            current = signature,
            maskedRects = rects,
            detectInsideMaskChange = detectInside
        )

        // كان هناك طلب قوة (تفاعل/إعادة مسح) — نُعالج حتى لو كان الإطار يبدو غير متغيّر
        val forced = forceOcrNext.getAndSet(false)

        // إعادة مسح للتأكيد أو تغير فعلي
        if (diff.kind == FrameChangeKind.UNCHANGED && !forced) {
            lastSignature = signature
            // نصوص ساكنة (PDF / لعبة / نصوص جاهزة): فرق الإطارات لا يلتقطها
            // لأن الشاشة لا تتغيّر. ندير مسحاً خاملاً دورياً كل IDLE_RESCAN_MS
            // لاستكشاف النص الساكن وترجمة ما لم يُلتقط في أول مسح للمشهد.
            // (الـ tracking + الكاش يمنعان إعادة الترجمة/الصناديق المكررة.)
            if (now - lastIdleOcrMs < IDLE_RESCAN_MS) {
                scheduleNextCapture(now, idle = true)
                try { bitmap.recycle() } catch (_: Exception) {}
                return
            }
            lastIdleOcrMs = now
            // في وضع OVER ومع نوافذ: نلتقط إطاراً نظيفاً (نبضة) كي لا يقرأ OCR
            // نصوص الصناديق العربية كمحتوى أجنبي.
            if (detectInside) {
                try { bitmap.recycle() } catch (_: Exception) {}
                startPulse()
            } else {
                runOcr(bitmap)
            }
            return
        }

        lastSignature = signature

        // في وضع OVER ومع وجود نوافذ: نلتقط إطاراً نظيفاً (بعد إخفاء النوافذ لحظياً)
        // (عند الطلب القسري نتخطى النبضة ونحلل الإطار مباشرة)
        if (detectInside && !forced) {
            startPulse()
            try { bitmap.recycle() } catch (_: Exception) {}
            return
        }

        runOcr(bitmap)
    }

    private fun startPulse() {
        if (pulsePending) return
        pulsePending = true
        try {
            OverlayManager.setHiddenForCapture(true)
            capture.requestFrame()
        } catch (e: Exception) {
            pulsePending = false
            OverlayManager.setHiddenForCapture(false)
        }
    }

    private fun handlePulseFrame(bitmap: android.graphics.Bitmap) {
        pulsePending = false
        lastSignature = computeSignature(bitmap)
        // معالجة الإطار النظيف عبر OCR، ثم إعادة إظهار النوافذ بعد اكتمال النتيجة
        runOcr(bitmap, onComplete = {
            mainHandler.post {
                OverlayManager.setHiddenForCapture(false)
                capture.requestFrame() // إعادة تنظيم خط الأساس مع النوافذ المرئية
            }
        })
    }

    private fun onCaptureStopped() {
        if (isRunning.get()) {
            stop("تم إيقاف التقاط الشاشة")
        }
    }

    // ---------------- OCR & المعالجة ----------------

    private fun runOcr(bitmap: android.graphics.Bitmap, onComplete: (() -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (now - lastOcrAtMs < OCR_MIN_INTERVAL_MS) {
            // حد أدنى لمعدل OCR: لا تراكم مهام
            onComplete?.invoke()
            try { bitmap.recycle() } catch (_: Exception) {}
            scheduleNextCapture(now, idle = false)
            return
        }
        lastOcrAtMs = now
        lastIdleOcrMs = now

        val screenW = capture.captureWidth
        val screenH = capture.captureHeight
        ocrEngine.process(bitmap) { text ->
            try {
                onOcrResult(text, screenW, screenH)
            } catch (e: Exception) {
                Log.e(tag, "onOcrResult error: ${e.message}", e)
            } finally {
                onComplete?.invoke()
            }
        }
    }

    private fun onOcrResult(text: com.google.mlkit.vision.text.Text?, screenW: Int, screenH: Int) {
        if (!isRunning.get()) return

        val lines = TextDetector.detect(text, screenW, screenH, screenW, screenH)
        val blocks = TextDetector.groupLines(lines)
            .filter { TextDetector.isRelevantGameText(it, TranslatorSettings.targetLang) }

        val candidates = blocks.map { block ->
            val avgConf = if (block.lines.isNotEmpty()) {
                block.lines.fold(0f) { acc, line -> acc + line.confidence } / block.lines.size
            } else 0f
            TextCandidate(block.text, block.rect, avgConf)
        }

        val decision = processor.process(
            candidates = candidates,
            sourceLang = TranslatorSettings.sourceLang,
            targetLang = TranslatorSettings.targetLang,
            ignoreTopPx = statusBarHeightPx
        )

        // 1) عرض الترجمات الجاهزة (من الكاش)
        var cacheHits = decision.cacheHits
        for (show in decision.toShow) {
            val track = tracking.getTrack(show.trackId) ?: continue
            OverlayManager.showOrUpdate(show.trackId, show.text, track.rect)
        }
        totalCacheHits.addAndGet(cacheHits)

        // 2) إزالة صناديق النصوص المختفية
        for (id in decision.toRemove) {
            OverlayManager.remove(id)
        }

        // 3) إرسال النصوص الجديدة للترجمة
        val textToTracks = HashMap<String, ArrayList<String>>()
        for (req in decision.toTranslate) {
            textToTracks.getOrPut(req.text) { ArrayList() }.add(req.trackId)
        }
        if (textToTracks.isNotEmpty()) {
            translation.submit(
                texts = textToTracks.keys.toList(),
                sourceLang = TranslatorSettings.sourceLang,
                targetLang = TranslatorSettings.targetLang,
                engineMode = TranslatorSettings.engineMode
            ) { results ->
                applyTranslations(results, textToTracks)
            }
        }

        detectedBlocks = decision.detected

        // 4) جدولة إعادة مسح لتأكيد النصوص غير المؤكدة (ثقة منخفضة)
        if (tracking.hasUnconfirmedPending()) {
            confirmRescanAtMs = System.currentTimeMillis() + CONFIRM_RESCAN_DELAY_MS
        }

        // 5) معدل الفحص المتكيف: سريع عند التغيّر، بطيء عند السكون
        val active = decision.toTranslate.isNotEmpty() || decision.toShow.isNotEmpty() ||
            decision.toRemove.isNotEmpty() || candidates.isNotEmpty()
        scheduleNextCapture(System.currentTimeMillis(), idle = !active)

        publishStatus(
            ServiceState.RUNNING,
            buildStatusMessage(decision, cacheHits),
            detectedBlocks = decision.detected,
            activeOverlays = OverlayManager.sizeBySource(OverlayManager.SOURCE_OCR)
        )
    }

    /** استقبال نتائج الترجمة: تُعرض فقط إذا كان النص المسار لا يزال موجوداً ونفس النص. */
    private fun applyTranslations(
        results: Map<String, TranslationResult>,
        textToTracks: Map<String, ArrayList<String>>
    ) {
        if (!isRunning.get()) return
        var anySuccess = false
        for ((text, res) in results) {
            if (!res.isSuccess) continue
            val translated = res.translatedText ?: continue
            val trackIds = textToTracks[text] ?: continue
            anySuccess = true
            lastEngine = res.engine
            for (trackId in trackIds) {
                val track = tracking.getTrack(trackId) ?: continue // النص اختفى — لا تعرض نتيجة متأخرة
                if (TextDetector.normalizeKey(track.text) != TextDetector.normalizeKey(text)) {
                    continue // النص تغيّر — لا تعرض نتيجة قديمة
                }
                TranslationCacheManager.put(
                    TranslatorSettings.sourceLang,
                    TranslatorSettings.targetLang,
                    text,
                    translated
                )
                OverlayManager.showOrUpdate(trackId, translated, track.rect)
                TranslatorSettings.recordHistory(text, translated,
                    TranslatorSettings.sourceLang, TranslatorSettings.targetLang, res.engine)
                totalTranslated.incrementAndGet()
            }
        }
        if (!anySuccess && results.isNotEmpty()) {
            lastError = "تعذّرت ترجمة بعض النصوص"
        } else {
            lastError = null
        }
        publishStatus(
            ServiceState.RUNNING,
            if (anySuccess) "تمت ترجمة ${results.count { it.value.isSuccess }} نص عبر $lastEngine"
            else "جاري المراقبة",
            activeOverlays = OverlayManager.sizeBySource(OverlayManager.SOURCE_OCR)
        )
    }

    // ---------------- المراقبة الدورية ----------------

    private fun startHousekeeper() {
        housekeeperJob = scope.launch {
            var lastCleanup = 0L
            while (isRunning.get()) {
                delay(HOUSEKEEPER_INTERVAL_MS)
                if (!isRunning.get()) break
                val now = System.currentTimeMillis()

                // إعادة مسح لتأكيد النصوص غير المؤكدة
                if (tracking.hasUnconfirmedPending() && now >= confirmRescanAtMs) {
                    forceOcrNext.set(true)
                    capture.requestFrame()
                }

                // تنظيف الكاش دورياً
                if (now - lastCleanup > CACHE_CLEANUP_INTERVAL_MS) {
                    TranslationCacheManager.cleanupExpired(now)
                    lastCleanup = now
                }
            }
        }
    }

    // ---------------- مساعدات ----------------

    private fun computeSignature(bitmap: android.graphics.Bitmap): FrameSignature {
        return FrameDiffDetector.sampleSignature(bitmap.width, bitmap.height) { x, y ->
            bitmap.getPixel(x, y)
        }
    }

    private fun scheduleNextCapture(now: Long, idle: Boolean) {
        val delayMs = if (idle) IDLE_INTERVAL_MS else ACTIVE_INTERVAL_MS
        nextCaptureAtMs = now + delayMs
        // طلب إطار عند انتهاء فترة التنظيم: بدون هذا الطلب تموت الحلقة بعد الدورة
        // الأولى (لا يصل إطار → لا OCR → لا ترجمة). يزيل أي مهمة سابقة لتجنب تراكمها.
        captureSchedulerRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            if (isRunning.get()) capture.requestFrame()
        }
        captureSchedulerRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun buildStatusMessage(decision: FrameDecision, cacheHits: Int): String {
        val parts = ArrayList<String>()
        if (decision.detected > 0) parts.add("نصوص: ${decision.detected}")
        if (decision.toTranslate.isNotEmpty()) parts.add("تترجم: ${decision.toTranslate.size}")
        if (cacheHits > 0) parts.add("كاش: $cacheHits")
        if (decision.toRemove.isNotEmpty()) parts.add("أُزيلت: ${decision.toRemove.size}")
        return if (parts.isEmpty()) "جاري المراقبة — لا توجد نصوص أجنبية على الشاشة"
        else parts.joinToString(" | ")
    }

    private fun publishStatus(
        state: ServiceState,
        message: String,
        detectedBlocks: Int = currentStatus.detectedBlocks,
        activeOverlays: Int = currentStatus.activeOverlays,
        lastEngine: String = this.lastEngine,
        lastError: String? = null
    ) {
        val snapshot = ServiceStatusSnapshot(
            state = state,
            message = message,
            detectedBlocks = detectedBlocks,
            translatedCount = totalTranslated.get(),
            cacheHits = totalCacheHits.get(),
            activeOverlays = activeOverlays,
            lastEngine = lastEngine,
            lastError = lastError ?: this.lastError
        )
        currentStatus = snapshot
        statusListener(snapshot)
    }

    companion object {
        /** معدل الفحص السريع (عند التغيّر). */
        private const val ACTIVE_INTERVAL_MS = 240L
        /** معدل الفحص البطيء (عند السكون). */
        private const val IDLE_INTERVAL_MS = 900L
        /** الحد الأدنى لمعدل OCR (منع تراكم المهام). */
        private const val OCR_MIN_INTERVAL_MS = 200L
        /** فترة إعادة المسح الخاملة لاكتشاف النصوص الساكنة (PDF/لعبة/نصوص جاهزة). */
        private const val IDLE_RESCAN_MS = 2000L
        /** تأخير إعادة المسح لتأكيد النصوص غير المؤكدة. */
        private const val CONFIRM_RESCAN_DELAY_MS = 350L
        /** فترة المراقبة الدورية. */
        private const val HOUSEKEEPER_INTERVAL_MS = 400L
        /** فترة تنظيف الكاش. */
        private const val CACHE_CLEANUP_INTERVAL_MS = 5L * 60 * 1000
    }
}
