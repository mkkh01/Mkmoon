package com.arabgame.translate

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private var startingService = false

    // نتيجة طلب إذن التقاط الشاشة (MediaProjection)
    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (this.isFinishing) return@registerForActivityResult
        if (result.resultCode == RESULT_OK && result.data != null) {
            try {
                val intent = Intent(this, OverlayService::class.java).apply {
                    putExtra(OverlayService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(OverlayService.EXTRA_DATA, result.data)
                }
                ContextCompat.startForegroundService(this, intent)
                updateStatus("الخدمة تعمل ✅ ارفع التطبيق الذي تريد ترجمته الآن.")
            } catch (e: Exception) {
                updateStatus("حدث خطأ أثناء بدء الخدمة: ${e.message}")
            }
        } else {
            updateStatus("تم رفض إذن التقاط الشاشة. لن يعمل الـ OCR للنصوص المرسومة.")
        }
        startingService = false
    }

    // طلب إذن الإشعارات (أندرويد 13 فأعلى)
    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        startCaptureFlow()
    }

    override fun onResume() {
        super.onResume()
        // عندما تكون الخدمة تعمل لا نغيّر رسالة الإنجاز الظاهرة للمستخدم
        if (OverlayService.isRunning) return
        val overlayOn = Settings.canDrawOverlays(this)
        if (!overlayOn) {
            updateStatus("فعّل إذن النافذة العائمة أولاً (زر رقم 2)، ثم اضغط بدء الخدمة (زر رقم 3).")
        } else {
            updateStatus("اضغط بدء الخدمة (زر رقم 3) ثم افتح النص الذي تريد ترجمتُه.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.tvStatus)

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                updateStatus("إذن النافذة العائمة مفعّل ✅")
            }
        }

        findViewById<Button>(R.id.btnStart).setOnClickListener {
            if (startingService) return@setOnClickListener
            startingService = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) // callback → startCaptureFlow
            } else {
                startCaptureFlow()
            }
        }

        updateStatus("1) فعّل خدمة إمكانية الوصول\n2) منح إذن النافذة العائمة\n3) اضغط بدء الخدمة")
    }

    private fun startCaptureFlow() {
        if (!Settings.canDrawOverlays(this)) {
            updateStatus("يلزم منح إذن النافذة العائمة أولاً (زر رقم 2).")
            startingService = false
            return
        }
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                    as android.media.projection.MediaProjectionManager
            mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
        } catch (e: Exception) {
            updateStatus("تعذّر طلب إذن التقاط الشاشة: ${e.message}")
            startingService = false
        }
    }

    private fun updateStatus(s: String) {
        try {
            if (!isFinishing) {
                statusText.text = s
            }
        } catch (_: Exception) {}
    }
}
