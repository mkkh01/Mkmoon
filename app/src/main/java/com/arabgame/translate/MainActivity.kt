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

    // نتيجة طلب إذن التقاط الشاشة (MediaProjection)
    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val intent = Intent(this, OverlayService::class.java).apply {
                putExtra(OverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(OverlayService.EXTRA_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
            updateStatus("الخدمة تعمل ✅ ارفع التطبيق الذي تريد ترجمته الآن.")
        } else {
            updateStatus("تم رفض إذن التقاط الشاشة. لن يعمل الـ OCR للنصوص المرسومة.")
        }
    }

    // طلب إذن الإشعارات (أندرويد 13 فأعلى)
    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        startCaptureFlow()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.tvStatus)

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            // فتح إعدادات إمكانية الوصول لتفعيل الخدمة يدوياً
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                startCaptureFlow()
            }
        }

        updateStatus("1) فعّل خدمة إمكانية الوصول\n2) منح إذن النافذة العائمة\n3) اضغط بدء الخدمة")
    }

    private fun startCaptureFlow() {
        if (!Settings.canDrawOverlays(this)) {
            updateStatus("يلزم منح إذن النافذة العائمة أولاً (زر رقم 2).")
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as android.media.projection.MediaProjectionManager
        mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun updateStatus(s: String) {
        statusText.text = s
    }
}
