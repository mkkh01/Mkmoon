package com.arabgame.translate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import java.util.concurrent.CopyOnWriteArraySet

/**
 * خدمة الخلفية: غلاف مسؤول عن الإشعار وإدارة دورة حياة الخدمة،
 * بينما كل منطق الالتقاط/OCR/الترجمة/العرض مُفوَّض إلى [TranslationSessionController].
 *
 * الإيقاف كامل وموثوق: لا إعادة تشغيل تلقائية (START_NOT_STICKY) ولا بقايا للجلسة.
 */
class OverlayService : Service() {

    private val tag = "OverlayService"
    private var controller: TranslationSessionController? = null

    companion object {
        private const val NOTIF_ID = 1001
        const val CHANNEL_ID = "screen_translator_overlay"
        const val ACTION_START = "com.arabgame.translate.ACTION_START"
        const val ACTION_STOP = "com.arabgame.translate.ACTION_STOP"
        const val ACTION_REFRESH = "com.arabgame.translate.ACTION_REFRESH"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"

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

        /** إشعار من خدمة إمكانية الوصول عند ضغطة أو تغير نافذة لتسريع الاكتشاف. */
        fun notifyScreenInteraction() {
            val svc = activeInstance ?: return
            if (!isRunning) return
            svc.controller?.notifyInteraction()
        }

        @Volatile private var activeInstance: OverlayService? = null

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
        createNotificationChannel()
        controller = TranslationSessionController(applicationContext) { snapshot ->
            isRunning = snapshot.state == ServiceState.RUNNING || snapshot.state == ServiceState.STARTING
            emitStatus(snapshot)
            // تحديث الإشعار باستمرار مع حالة الجلسة
            if (snapshot.state == ServiceState.RUNNING || snapshot.state == ServiceState.STARTING) {
                pushNotificationStatus(snapshot.message)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                controller?.stop("تم إيقاف خدمة الترجمة")
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                controller?.refresh()
                return START_NOT_STICKY
            }
        }

        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        if (data == null) {
            Log.w(tag, "onStartCommand called without MediaProjection consent intent")
            emitStatus(
                ServiceStatusSnapshot(
                    ServiceState.ERROR,
                    "يلزم منح إذن التقاط الشاشة لبدء الخدمة",
                    lastError = "Missing MediaProjection intent"
                )
            )
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundSafely()
        controller?.start(resultCode, data)
        return START_NOT_STICKY
    }

    private fun startForegroundSafely() {
        try {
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
        } catch (e: Exception) {
            Log.e(tag, "startForeground failed: ${e.message}", e)
            emitStatus(
                ServiceStatusSnapshot(
                    ServiceState.ERROR,
                    "تعذّر تشغيل الخدمة في الخلفية: ${e.message}",
                    lastError = e.message
                )
            )
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.onConfigurationChanged()
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        controller?.stop("")
        controller = null
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- الإشعار ----------------

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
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
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(message))
        } catch (_: Exception) {}
    }
}
