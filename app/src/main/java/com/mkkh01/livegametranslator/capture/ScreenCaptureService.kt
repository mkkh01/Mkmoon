package com.mkkh01.livegametranslator.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.mkkh01.livegametranslator.MainActivity
import com.mkkh01.livegametranslator.R
import com.mkkh01.livegametranslator.app.AppContainer
import com.mkkh01.livegametranslator.app.TranslatorApplication
import com.mkkh01.livegametranslator.core.logging.SystemLog
import com.mkkh01.livegametranslator.core.model.SessionError
import com.mkkh01.livegametranslator.core.model.SessionStatus
import com.mkkh01.livegametranslator.pipeline.FrameSnapshot
import com.mkkh01.livegametranslator.pipeline.TranslationPipeline
import com.mkkh01.livegametranslator.util.BitmapUtils
import com.mkkh01.livegametranslator.util.IncidentLog
import com.mkkh01.livegametranslator.util.Logx

/**
 * Foreground service (type: mediaProjection) that owns the MediaProjection session.
 *
 * Responsibilities:
 *  - promote itself to foreground *before* creating the projection (required on Android 14+),
 *  - create ImageReader + VirtualDisplay at a reduced resolution,
 *  - deliver throttled frames to [TranslationPipeline],
 *  - handle MediaProjection.Callback.onStop, rotation and user stop,
 *  - release every native resource on stop.
 */
class ScreenCaptureService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Frame conversion runs here, never on the main thread. Copying 1080x2340 pixels on the UI
     * thread while a game is rendering was the most likely cause of the "app freezes/stops as soon
     * as a game opens" report: it blocks the main looper long enough for an ANR.
     */
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private lateinit var container: AppContainer

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    @Volatile
    private var virtualDisplay: VirtualDisplay? = null
    @Volatile
    private var imageReader: ImageReader? = null
    @Volatile
    private var pipeline: TranslationPipeline? = null

    private var lastFrameAtMs = 0L
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureDensityDpi = 0
    @Volatile
    private var paused = false
    @Volatile
    private var stopping = false
    private var foregroundStarted = false
    private var frameErrors = 0
    private var lastFrameReceivedAtMs = 0L
    private var lastNoFrameWarningAtMs = 0L
    @Volatile
    private var captureCleanupPending = false
    private var pendingStartIntent: Intent? = null
    private var reauthState = false
    @Volatile
    private var sessionGeneration = 0
    private var overloadSinceMs = 0L

    /**
     * Watches the capture session while it runs.
     *
     * A missing frame is a diagnostic, not proof that Android stopped MediaProjection. Only
     * Callback.onStop is authoritative for revocation. LoadGovernor already paces analysis, so
     * this watchdog must never rebuild the VirtualDisplay on the same projection.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            if (projection == null || stopping || paused) return
            val now = SystemClock.elapsedRealtime()
            if (lastFrameReceivedAtMs > 0 && now - lastFrameReceivedAtMs > NO_FRAME_TIMEOUT_MS &&
                (lastNoFrameWarningAtMs == 0L ||
                    now - lastNoFrameWarningAtMs > NO_FRAME_WARNING_INTERVAL_MS)
            ) {
                lastNoFrameWarningAtMs = now
                IncidentLog.record("WATCHDOG", "no captured image for ${now - lastFrameReceivedAtMs} ms")
                SystemLog.w(
                    SystemLog.TAG_WATCHDOG,
                    "no captured image for ${now - lastFrameReceivedAtMs} ms; awaiting MediaProjection callback",
                )
            }
            val governor = container.loadGovernor
            if (governor.recommendedIntervalMs() >= OVERLOAD_INTERVAL_MS) {
                if (overloadSinceMs == 0L) overloadSinceMs = now
                if (now - overloadSinceMs > OVERLOAD_PATIENCE_MS) {
                    overloadSinceMs = now
                    IncidentLog.record("WATCHDOG", "analysis remains paced at ${governor.recommendedIntervalMs()} ms")
                    SystemLog.w(SystemLog.TAG_GOVERNOR, "device remains overloaded; capture surface retained and analysis paced")
                }
            } else {
                overloadSinceMs = 0L
            }
            mainHandler.postDelayed(this, WATCHDOG_PERIOD_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        container = (application as TranslatorApplication).container
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startSession(intent)
            ACTION_STOP -> {
                stopSession(reason = null)
                return START_NOT_STICKY
            }

            ACTION_PAUSE -> {
                if (pipeline != null) {
                    paused = true
                    mainHandler.removeCallbacks(watchdog)
                    pipeline?.pause()
                    container.overlayManager.setPaused(true)
                    container.captureController.onServiceState(SessionStatus.PAUSED)
                    updateNotification()
                }
            }

            ACTION_RESUME -> {
                if (pipeline != null) {
                    paused = false
                    lastFrameReceivedAtMs = SystemClock.elapsedRealtime()
                    lastNoFrameWarningAtMs = 0L
                    lastFrameAtMs = 0L
                    pipeline?.resume()
                    container.overlayManager.setPaused(false)
                    container.captureController.onServiceState(SessionStatus.RUNNING)
                    updateNotification()
                    mainHandler.removeCallbacks(watchdog)
                    mainHandler.postDelayed(watchdog, WATCHDOG_PERIOD_MS)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (projection == null || stopping) return
        val generation = sessionGeneration
        ensureCaptureThread().post {
            if (stopping || generation != sessionGeneration) return@post
            val (width, height) = currentScreenSize()
            resizeCapture(width, height)
        }
    }

    override fun onDestroy() {
        releaseEverything()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ session

    private fun startSession(intent: Intent) {
        if (projection != null) {
            Logx.w("session already running")
            return
        }
        if (captureCleanupPending) {
            pendingStartIntent = intent
            SystemLog.i(SystemLog.TAG_SESSION, "new consent queued until prior capture resources are released")
            return
        }
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            container.captureController.onCaptureFailed(
                SessionError.CAPTURE_PERMISSION_DENIED,
                getString(R.string.error_capture_denied),
            )
            container.diagnostics.onError("capture permission denied")
            stopSelf()
            return
        }

        // API 34+ requires the FGS with type mediaProjection to be running before
        // getMediaProjection() is called; below that a plain foreground start is enough.
        startForegroundCompat()

        if (!container.overlayManager.hasPermission()) {
            container.captureController.onCaptureFailed(
                SessionError.OVERLAY_PERMISSION_MISSING,
                getString(R.string.error_overlay_permission),
            )
            stopSession(reason = null)
            return
        }

        val manager = getSystemService(MediaProjectionManager::class.java)
        val mediaProjection = try {
            manager.getMediaProjection(resultCode, resultData)
        } catch (error: Throwable) {
            Logx.e("getMediaProjection failed", error)
            null
        }
        if (mediaProjection == null) {
            container.captureController.onCaptureFailed(
                SessionError.SERVICE_START_FAILED,
                getString(R.string.error_capture_denied),
            )
            stopSession(reason = null)
            return
        }

        projection = mediaProjection
        sessionGeneration++
        val generation = sessionGeneration
        SystemLog.i(SystemLog.TAG_SESSION, "session started gen=$generation resultCode=$resultCode engine=${container.settingsState.value.engine}")
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post {
                    // A callback from an old session must never touch a new session.
                    if (stopping || generation != sessionGeneration) return@post
                    Logx.w("projection stopped by system")
                    SystemLog.e(SystemLog.TAG_CAPTURE, "projection stopped by system (paused=$paused)")
                    IncidentLog.record(
                        "PROJECTION",
                        "stopped by the system while ${if (paused) "paused" else "running"}",
                    )
                    // The system revoked this capture: the in-process projection can never be
                    // revived — a second getMediaProjection with the same result data throws
                    // SecurityException on every modern Android version. Stop retrying and ask
                    // for fresh consent.
                    enterReauthState()
                }
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
                ensureCaptureThread().post {
                    if (stopping || generation != sessionGeneration) return@post
                    resizeCapture(width, height)
                }
            }
        }
        projectionCallback = callback
        mediaProjection.registerCallback(callback, mainHandler)

        val settings = container.settingsState.value
        container.overlayManager.attach(settings)
        container.overlayManager.setPaused(false)
        container.overlayManager.setTranslationVisible(settings.showOverlay)

        val newPipeline = container.createPipeline()
        pipeline = newPipeline
        newPipeline.start()
        newPipeline.prepareModels()

        createCapture()
        lastFrameReceivedAtMs = SystemClock.elapsedRealtime()
        overloadSinceMs = 0L
        reauthState = false
        mainHandler.removeCallbacks(watchdog)
        mainHandler.postDelayed(watchdog, WATCHDOG_PERIOD_MS)
        container.captureController.onServiceState(SessionStatus.RUNNING)
        container.diagnostics.setSessionStatus(SessionStatus.RUNNING)
        updateNotification()
    }

    /**
     * The system revoked capture. Release the dead projection but keep the foreground service and
     * the notification alive with a one-tap "re-grant" action, so the user can restore the session
     * without starting over from the home screen.
     */
    private fun enterReauthState() {
        if (reauthState || stopping) return
        reauthState = true
        SystemLog.e(SystemLog.TAG_CAPTURE, "entering re-grant state: system revoked the capture, fresh consent required")
        mainHandler.removeCallbacks(watchdog)
        releaseEverything()
        container.captureController.onCaptureFailed(
            SessionError.PROJECTION_REAUTH_REQUIRED,
            getString(R.string.error_reauth_required),
        )
        container.diagnostics.setSessionStatus(SessionStatus.ERROR)
        container.diagnostics.onError("capture revoked by system: re-grant required")
        updateNotification()
    }

    private fun stopSession(reason: SessionError?) {
        SystemLog.i(SystemLog.TAG_SESSION, "session stopping reason=$reason")
        if (stopping) return
        stopping = true
        releaseEverything()
        container.captureController.onServiceState(
            if (reason == null) SessionStatus.IDLE else SessionStatus.ERROR,
            message = when (reason) {
                SessionError.PROJECTION_STOPPED_BY_SYSTEM -> getString(R.string.error_projection_stopped)
                else -> null
            },
            error = reason,
        )
        container.diagnostics.setSessionStatus(
            if (reason == null) SessionStatus.IDLE else SessionStatus.ERROR,
        )
        reauthState = false
        if (foregroundStarted) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            foregroundStarted = false
        }
        stopSelf()
    }

    private fun releaseEverything() {
        mainHandler.removeCallbacks(watchdog)
        val reader = imageReader
        val display = virtualDisplay
        val activeProjection = projection
        val activeProjectionCallback = projectionCallback
        val thread = captureThread
        val handler = captureHandler
        captureCleanupPending = true
        imageReader = null
        virtualDisplay = null
        projectionCallback = null
        projection = null
        pipeline?.stop()
        pipeline = null
        container.overlayManager.detach()
        container.overlayManager.clearTranslations()
        captureThread = null
        captureHandler = null
        val closeCaptureResources = Runnable {
            try {
                display?.setSurface(null)
            } catch (error: Exception) {
                SystemLog.e(SystemLog.TAG_CAPTURE, "virtual display surface detach failed", error)
            }
            try {
                display?.release()
            } catch (error: Exception) {
                SystemLog.e(SystemLog.TAG_CAPTURE, "virtual display release failed", error)
            }
            reader?.let {
                try {
                    it.setOnImageAvailableListener(null, null)
                    it.close()
                } catch (error: Exception) {
                    SystemLog.e(SystemLog.TAG_CAPTURE, "image reader close failed", error)
                }
            }
            try {
                activeProjectionCallback?.let { activeProjection?.unregisterCallback(it) }
            } catch (error: Exception) {
                SystemLog.e(SystemLog.TAG_CAPTURE, "projection callback unregister failed", error)
            }
            try {
                activeProjection?.stop()
            } catch (error: Exception) {
                SystemLog.e(SystemLog.TAG_CAPTURE, "projection stop failed", error)
            }
            thread?.quitSafely()
            mainHandler.post {
                captureCleanupPending = false
                val pending = pendingStartIntent
                pendingStartIntent = null
                if (pending != null && !stopping) startSession(pending)
            }
        }
        if (handler?.post(closeCaptureResources) != true) closeCaptureResources.run()
    }

    private fun ensureCaptureThread(): Handler {
        captureHandler?.let { return it }
        val thread = HandlerThread("LGT-capture").also { it.start() }
        captureThread = thread
        val handler = Handler(thread.looper)
        captureHandler = handler
        return handler
    }

    // ------------------------------------------------------------------ capture

    private fun createCapture() {
        val currentProjection = projection ?: return
        val settings = container.settingsState.value
        val (w, h) = currentScreenSize()
        val (width, height, densityDpi) = captureSize(w, h, settings.effectiveCaptureScale)
        captureWidth = width
        captureHeight = height
        captureDensityDpi = densityDpi

        val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 3)
        imageReader = reader
        reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, ensureCaptureThread())

        virtualDisplay = currentProjection.createVirtualDisplay(
            "LGT-capture",
            captureWidth,
            captureHeight,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler,
        )
        Logx.i("capture started ${captureWidth}x$captureHeight (screen ${w}x$h)")
        SystemLog.i(SystemLog.TAG_CAPTURE, "virtual display created ${captureWidth}x$captureHeight scale=${settings.effectiveCaptureScale}")
    }

    private fun captureSize(width: Int, height: Int, requestedScale: Int): Triple<Int, Int, Int> {
        val scale = requestedScale.coerceIn(1, 3)
        return Triple(
            (width / scale).coerceAtLeast(MIN_CAPTURE_SIDE),
            (height / scale).coerceAtLeast(MIN_CAPTURE_SIDE),
            (resources.displayMetrics.densityDpi / scale).coerceAtLeast(120),
        )
    }

    /** Replaces the reader surface in-place; one projection creates exactly one VirtualDisplay. */
    private fun resizeCapture(contentWidth: Int, contentHeight: Int) {
        val display = virtualDisplay ?: return
        if (contentWidth <= 0 || contentHeight <= 0) return
        val settings = container.settingsState.value
        val (newWidth, newHeight, densityDpi) =
            captureSize(contentWidth, contentHeight, settings.effectiveCaptureScale)
        if (newWidth == captureWidth && newHeight == captureHeight) {
            if (densityDpi != captureDensityDpi) {
                try {
                    display.resize(newWidth, newHeight, densityDpi)
                    captureDensityDpi = densityDpi
                } catch (error: Exception) {
                    IncidentLog.record("CAPTURE_RESIZE", "density update failed", error)
                    SystemLog.e(SystemLog.TAG_CAPTURE, "virtual display density update failed", error)
                    container.diagnostics.onError("capture density update failed: ${error.message ?: error.javaClass.simpleName}")
                }
            }
            return
        }

        val newReader = ImageReader.newInstance(newWidth, newHeight, PixelFormat.RGBA_8888, 3)
        newReader.setOnImageAvailableListener({ reader -> onImageAvailable(reader) }, ensureCaptureThread())
        val oldReader = imageReader
        val oldWidth = captureWidth
        val oldHeight = captureHeight
        val oldDensityDpi = captureDensityDpi
        try {
            display.setSurface(newReader.surface)
            display.resize(newWidth, newHeight, densityDpi)
        } catch (error: Exception) {
            try {
                display.setSurface(oldReader?.surface)
                display.resize(oldWidth, oldHeight, oldDensityDpi)
            } catch (rollbackError: Exception) {
                SystemLog.e(SystemLog.TAG_CAPTURE, "virtual display resize rollback failed", rollbackError)
            }
            newReader.setOnImageAvailableListener(null, null)
            newReader.close()
            IncidentLog.record("CAPTURE_RESIZE", "surface resize failed", error)
            SystemLog.e(SystemLog.TAG_CAPTURE, "virtual display resize failed", error)
            container.diagnostics.onError("capture resize failed: ${error.message ?: error.javaClass.simpleName}")
            return
        }
        imageReader = newReader
        captureWidth = newWidth
        captureHeight = newHeight
        captureDensityDpi = densityDpi
        try {
            oldReader?.setOnImageAvailableListener(null, null)
            oldReader?.close()
        } catch (error: Exception) {
            SystemLog.e(SystemLog.TAG_CAPTURE, "retired image reader close failed", error)
        }
        lastFrameAtMs = 0L
        SystemLog.i(SystemLog.TAG_CAPTURE, "virtual display resized in place ${newWidth}x$newHeight")
    }

    private fun onImageAvailable(reader: ImageReader) {
        if (reader !== imageReader) return
        val image = try {
            reader.acquireLatestImage()
        } catch (error: Throwable) {
            Logx.w("acquireLatestImage failed", error)
            null
        } ?: return

        try {
            if (reader !== imageReader) return
            lastFrameReceivedAtMs = SystemClock.elapsedRealtime()
            if (paused || stopping) return
            // The governor slows us down automatically when OCR cannot keep up (games).
            val settingsInterval = container.settingsState.value.analysisIntervalMs
            val governorInterval = container.loadGovernor.recommendedIntervalMs()
            val interval = maxOf(settingsInterval, governorInterval)
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAtMs < interval) return
            lastFrameAtMs = now

            val bitmap = BitmapUtils.imageToBitmap(image) ?: return
            container.diagnostics.onFrameCaptured()
            container.diagnostics.onPacing(governorInterval)
            pipeline?.submit(FrameSnapshot(bitmap = bitmap, capturedAtMs = System.currentTimeMillis()))
                ?: run { if (!bitmap.isRecycled) bitmap.recycle() }
        } catch (error: Throwable) {
            Logx.w("frame conversion failed", error)
            if (frameErrors++ < MAX_LOGGED_FRAME_ERRORS) {
                IncidentLog.record("FRAME", "conversion failed", error)
            }
        } finally {
            runCatching { image.close() }
        }
    }

    private fun currentScreenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val metrics = resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    // ------------------------------------------------------------------ notification

    private fun startForegroundCompat() {
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        foregroundStarted = true
    }

    private fun updateNotification() {
        if (!foregroundStarted) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(reauth = reauthState))
    }

    private fun buildNotification(reauth: Boolean = false): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val reauthAction = PendingIntent.getActivity(
            this,
            3,
            Intent(this, MainActivity::class.java)
                .setAction(MainActivity.ACTION_REAUTH)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pauseAction = PendingIntent.getService(
            this,
            1,
            if (paused) resumeIntent(this) else pauseIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopAction = PendingIntent.getService(
            this,
            2,
            stopIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = when {
            reauth -> getString(R.string.notif_reauth_text)
            paused -> getString(R.string.notif_paused_text)
            else -> getString(R.string.notif_running_text)
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_SESSION)
            .setSmallIcon(R.drawable.ic_stat_translate)
            .setContentTitle(getString(R.string.notif_running_title))
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                0,
                if (paused) getString(R.string.resume_session) else getString(R.string.pause_session),
                pauseAction,
            )
            .addAction(0, getString(R.string.stop_session), stopAction)
        if (reauth) {
            builder.addAction(
                0,
                getString(R.string.action_reauth_capture),
                reauthAction,
            )
        }
        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_SESSION) != null) return
        val channel = NotificationChannel(
            CHANNEL_SESSION,
            getString(R.string.notif_channel_session),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_running_text)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val ACTION_START = "com.mkkh01.livegametranslator.action.START"
        private const val ACTION_STOP = "com.mkkh01.livegametranslator.action.STOP"
        private const val ACTION_PAUSE = "com.mkkh01.livegametranslator.action.PAUSE"
        private const val ACTION_RESUME = "com.mkkh01.livegametranslator.action.RESUME"
        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val NOTIFICATION_ID = 4211
        private const val CHANNEL_SESSION = "translation_session"
        private const val MIN_CAPTURE_SIDE = 320
        private const val MAX_LOGGED_FRAME_ERRORS = 5
        private const val WATCHDOG_PERIOD_MS = 3_000L
        private const val NO_FRAME_TIMEOUT_MS = 5_000L
        private const val OVERLOAD_INTERVAL_MS = 780L
        private const val OVERLOAD_PATIENCE_MS = 8_000L
        private const val NO_FRAME_WARNING_INTERVAL_MS = 30_000L

        fun startIntent(context: Context, resultCode: Int, data: Intent): Intent =
            Intent(context, ScreenCaptureService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)

        fun stopIntent(context: Context): Intent =
            Intent(context, ScreenCaptureService::class.java).setAction(ACTION_STOP)

        fun pauseIntent(context: Context): Intent =
            Intent(context, ScreenCaptureService::class.java).setAction(ACTION_PAUSE)

        fun resumeIntent(context: Context): Intent =
            Intent(context, ScreenCaptureService::class.java).setAction(ACTION_RESUME)
    }
}
