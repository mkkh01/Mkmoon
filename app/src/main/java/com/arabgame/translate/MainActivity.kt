package com.arabgame.translate

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : AppCompatActivity() {

    private lateinit var statusDot: View
    private lateinit var tvStateBadge: TextView
    private lateinit var tvEngineBadge: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvStats: TextView
    private lateinit var tvModelStatus: TextView
    private lateinit var tvFontSizeValue: TextView
    private lateinit var tvOpacityValue: TextView
    private lateinit var tvPreviewOverlay: TextView
    private lateinit var tvCacheInfo: TextView
    private lateinit var tvEmptyHistory: TextView
    private lateinit var rvHistory: RecyclerView

    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnOverlay: Button
    private lateinit var btnAccessibility: Button
    private lateinit var btnDownloadModel: Button
    private lateinit var spinnerSource: Spinner
    private lateinit var spinnerTarget: Spinner
    private lateinit var seekFontSize: SeekBar
    private lateinit var seekOpacity: SeekBar
    private lateinit var radioPlacement: RadioGroup
    private lateinit var radioEngineMode: RadioGroup

    private val historyAdapter = HistoryAdapter()
    private var startingService = false
    private var suppressSpinnerCallback = false

    private val statusListener: (ServiceStatusSnapshot) -> Unit = { snap ->
        runOnUiThread { renderStatus(snap) }
    }

    private val modelListener: (ModelState, String) -> Unit = { state, msg ->
        runOnUiThread { renderModelStatus(state, msg) }
    }

    private val historyListener: (List<HistoryEntry>) -> Unit = { list ->
        runOnUiThread { renderHistory(list) }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        startingService = false
        if (isFinishing) return@registerForActivityResult
        if (result.resultCode == RESULT_OK && result.data != null) {
            try {
                val intent = Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_START
                    putExtra(OverlayService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(OverlayService.EXTRA_DATA, result.data)
                }
                ContextCompat.startForegroundService(this, intent)
                tvStatus.text = "تم تشغيل الخدمة — افتح اللعبة أو التطبيق الآن."
            } catch (e: Exception) {
                tvStatus.text = "حدث خطأ أثناء بدء الخدمة: ${e.message}"
            }
        } else {
            tvStatus.text = "تم رفض إذن التقاط الشاشة. لن يعمل OCR دون هذا الإذن."
        }
        refreshPermissionButtons()
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // المتابعة حتى لو رُفض إذن الإشعارات (الخدمة تظل تعمل لكن الإشعار قد يُخفى)
        requestMediaProjection()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TranslatorSettings.init(this)
        TranslationCacheManager.init(this)
        OverlayManager.init(this)

        setContentView(R.layout.activity_main)
        bindViews()
        setupLanguageSpinners()
        setupSlidersAndPlacement()
        setupButtons()
        setupHistoryList()

        // فحص/تجهيز نموذج ML Kit المحلي عند فتح التطبيق
        Translator.ensureModel(TranslatorSettings.sourceLang, TranslatorSettings.targetLang)
    }

    override fun onStart() {
        super.onStart()
        OverlayService.addStatusListener(statusListener)
        Translator.addModelStateListener(modelListener)
        TranslatorSettings.addHistoryListener(historyListener)
        renderStatus(OverlayService.currentStatus)
        renderModelStatus(Translator.modelState, Translator.modelMessage)
        renderHistory(TranslatorSettings.getHistory())
        refreshPermissionButtons()
        updatePreview()
    }

    override fun onStop() {
        OverlayService.removeStatusListener(statusListener)
        Translator.removeModelStateListener(modelListener)
        TranslatorSettings.removeHistoryListener(historyListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionButtons()
        updateCacheInfo()
    }

    private fun bindViews() {
        statusDot = findViewById(R.id.statusDot)
        tvStateBadge = findViewById(R.id.tvStateBadge)
        tvEngineBadge = findViewById(R.id.tvEngineBadge)
        tvStatus = findViewById(R.id.tvStatus)
        tvStats = findViewById(R.id.tvStats)
        tvModelStatus = findViewById(R.id.tvModelStatus)
        tvFontSizeValue = findViewById(R.id.tvFontSizeValue)
        tvOpacityValue = findViewById(R.id.tvOpacityValue)
        tvPreviewOverlay = findViewById(R.id.tvPreviewOverlay)
        tvCacheInfo = findViewById(R.id.tvCacheInfo)
        tvEmptyHistory = findViewById(R.id.tvEmptyHistory)
        rvHistory = findViewById(R.id.rvHistory)

        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnOverlay = findViewById(R.id.btnOverlay)
        btnAccessibility = findViewById(R.id.btnAccessibility)
        btnDownloadModel = findViewById(R.id.btnDownloadModel)
        spinnerSource = findViewById(R.id.spinnerSource)
        spinnerTarget = findViewById(R.id.spinnerTarget)
        seekFontSize = findViewById(R.id.seekFontSize)
        seekOpacity = findViewById(R.id.seekOpacity)
        radioPlacement = findViewById(R.id.radioPlacement)
        radioEngineMode = findViewById(R.id.radioEngineMode)
    }

    private fun setupLanguageSpinners() {
        val srcLabels = TranslatorSettings.sourceLanguages.map { it.displayName }
        val dstLabels = TranslatorSettings.targetLanguages.map { it.displayName }

        val srcAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, srcLabels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        val dstAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, dstLabels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

        suppressSpinnerCallback = true
        spinnerSource.adapter = srcAdapter
        spinnerTarget.adapter = dstAdapter

        val srcIdx = TranslatorSettings.sourceLanguages
            .indexOfFirst { it.code.equals(TranslatorSettings.sourceLang, ignoreCase = true) }
            .coerceAtLeast(0)
        val dstIdx = TranslatorSettings.targetLanguages
            .indexOfFirst { it.code.equals(TranslatorSettings.targetLang, ignoreCase = true) }
            .coerceAtLeast(0)
        spinnerSource.setSelection(srcIdx, false)
        spinnerTarget.setSelection(dstIdx, false)
        suppressSpinnerCallback = false

        val listener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerCallback) return
                val src = TranslatorSettings.sourceLanguages.getOrNull(spinnerSource.selectedItemPosition)?.code ?: "en"
                val dst = TranslatorSettings.targetLanguages.getOrNull(spinnerTarget.selectedItemPosition)?.code ?: "ar"
                if (src == dst) {
                    Toast.makeText(this@MainActivity, "يجب أن تختلف لغة المصدر عن الهدف", Toast.LENGTH_SHORT).show()
                    return
                }
                TranslatorSettings.setLanguages(src, dst)
                Translator.ensureModel(src, dst, forceRetry = true)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        spinnerSource.onItemSelectedListener = listener
        spinnerTarget.onItemSelectedListener = listener
    }

    private fun setupSlidersAndPlacement() {
        // Font scale: 0.7..1.8 → progress 0..110
        val initFontProgress = ((TranslatorSettings.fontScale - 0.7f) * 100f).toInt().coerceIn(0, 110)
        seekFontSize.progress = initFontProgress
        tvFontSizeValue.text = "${(TranslatorSettings.fontScale * 100).toInt()}%"

        seekFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val scale = 0.7f + (progress / 100f)
                tvFontSizeValue.text = "${(scale * 100).toInt()}%"
                if (fromUser) {
                    TranslatorSettings.setFontScale(scale)
                    updatePreview()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Opacity: 15..100 → progress 0..85
        val initOpacityProgress = (TranslatorSettings.bgOpacity - 15).coerceIn(0, 85)
        seekOpacity.progress = initOpacityProgress
        tvOpacityValue.text = "${TranslatorSettings.bgOpacity}%"

        seekOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val opacity = 15 + progress
                tvOpacityValue.text = "$opacity%"
                if (fromUser) {
                    TranslatorSettings.setBgOpacity(opacity)
                    updatePreview()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        when (TranslatorSettings.placement) {
            OverlayPlacement.OVER -> radioPlacement.check(R.id.radioOver)
            OverlayPlacement.BELOW -> radioPlacement.check(R.id.radioBelow)
        }
        radioPlacement.setOnCheckedChangeListener { _, checkedId ->
            val mode = if (checkedId == R.id.radioBelow) OverlayPlacement.BELOW else OverlayPlacement.OVER
            TranslatorSettings.setPlacement(mode)
        }

        when (TranslatorSettings.engineMode) {
            EngineMode.ONLINE_FIRST -> radioEngineMode.check(R.id.radioOnlineFirst)
            EngineMode.OFFLINE_ONLY -> radioEngineMode.check(R.id.radioOfflineOnly)
        }
        radioEngineMode.setOnCheckedChangeListener { _, checkedId ->
            val mode = if (checkedId == R.id.radioOfflineOnly) EngineMode.OFFLINE_ONLY else EngineMode.ONLINE_FIRST
            TranslatorSettings.setEngineMode(mode)
        }
    }

    private fun setupButtons() {
        btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "إذن النافذة العائمة مفعّل بالفعل", Toast.LENGTH_SHORT).show()
            }
        }

        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnStart.setOnClickListener {
            if (startingService) return@setOnClickListener
            if (!Settings.canDrawOverlays(this)) {
                tvStatus.text = "يلزم منح إذن النافذة العائمة أولاً لعرض الترجمة فوق الألعاب."
                Toast.makeText(this, "فعّل إذن النافذة العائمة أولاً", Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
                return@setOnClickListener
            }
            startingService = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                requestMediaProjection()
            }
        }

        btnStop.setOnClickListener {
            startingService = false
            try {
                val stopIntent = Intent(this, OverlayService::class.java).apply {
                    action = OverlayService.ACTION_STOP
                }
                startService(stopIntent)
            } catch (_: Exception) {
                stopService(Intent(this, OverlayService::class.java))
            }
            OverlayManager.removeAll()
        }

        btnDownloadModel.setOnClickListener {
            Translator.ensureModel(
                TranslatorSettings.sourceLang,
                TranslatorSettings.targetLang,
                forceRetry = true
            )
            Toast.makeText(this, "جاري تجهيز نموذج ML Kit...", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnClearHistory).setOnClickListener {
            TranslatorSettings.clearHistory()
            Toast.makeText(this, "تم مسح السجل", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnClearCache).setOnClickListener {
            TranslationCacheManager.clear()
            updateCacheInfo()
            Toast.makeText(this, "تم مسح كاش الترجمات", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupHistoryList() {
        rvHistory.layoutManager = LinearLayoutManager(this)
        rvHistory.adapter = historyAdapter
    }

    private fun requestMediaProjection() {
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
        } catch (e: Exception) {
            startingService = false
            tvStatus.text = "تعذّر طلب إذن التقاط الشاشة: ${e.message}"
        }
    }

    private fun renderStatus(snap: ServiceStatusSnapshot) {
        val (label, colorHex) = when (snap.state) {
            ServiceState.RUNNING -> "تعمل" to "#22C55E"
            ServiceState.STARTING -> "جاري البدء..." to "#F59E0B"
            ServiceState.ERROR -> "خطأ" to "#EF4444"
            ServiceState.STOPPED -> "متوقفة" to "#64748B"
        }
        tvStateBadge.text = label
        (statusDot.background?.mutate() as? GradientDrawable)?.setColor(Color.parseColor(colorHex))
        tvEngineBadge.text = "المحرك: ${snap.lastEngine}"
        tvStatus.text = if (!snap.lastError.isNullOrBlank()) {
            "${snap.message}\n(${snap.lastError})"
        } else {
            snap.message
        }
        tvStats.text = "مكتشفة: ${snap.detectedBlocks} | مترجمة: ${snap.translatedCount} | كاش: ${snap.cacheHits} | نشطة: ${snap.activeOverlays}"
        btnStart.isEnabled = snap.state != ServiceState.STARTING
        btnStop.isEnabled = snap.state == ServiceState.RUNNING || snap.state == ServiceState.STARTING
        updateCacheInfo()
    }

    private fun renderModelStatus(state: ModelState, msg: String) {
        tvModelStatus.text = msg
        val color = when (state) {
            ModelState.READY -> "#5EEAD4"
            ModelState.DOWNLOADING -> "#FBBF24"
            ModelState.UNAVAILABLE -> "#FCA5A5"
            ModelState.IDLE -> "#94A3B8"
        }
        tvModelStatus.setTextColor(Color.parseColor(color))
        btnDownloadModel.visibility = if (state == ModelState.READY) View.GONE else View.VISIBLE
    }

    private fun renderHistory(list: List<HistoryEntry>) {
        historyAdapter.submit(list)
        if (list.isEmpty()) {
            tvEmptyHistory.visibility = View.VISIBLE
            rvHistory.visibility = View.GONE
        } else {
            tvEmptyHistory.visibility = View.GONE
            rvHistory.visibility = View.VISIBLE
        }
        updateCacheInfo()
    }

    private fun updatePreview() {
        val dens = resources.displayMetrics.density
        tvPreviewOverlay.background = OverlayManager.createOverlayBackground(dens, TranslatorSettings.bgOpacity)
        val previewSp = (15f * TranslatorSettings.fontScale).coerceIn(11f, 28f)
        tvPreviewOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, previewSp)
    }

    private fun updateCacheInfo() {
        tvCacheInfo.text = "الترجمات المحفوظة في الكاش: ${TranslationCacheManager.size()}"
    }

    private fun refreshPermissionButtons() {
        val overlayGranted = Settings.canDrawOverlays(this)
        btnOverlay.text = if (overlayGranted) "النافذة العائمة ✓" else "إذن النافذة العائمة"
        btnOverlay.setTextColor(Color.parseColor(if (overlayGranted) "#5EEAD4" else "#FBBF24"))

        val accOn = TranslateAccessibilityService.isConnected
        btnAccessibility.text = if (accOn) "إمكانية الوصول ✓" else "إمكانية الوصول (اختياري)"
        btnAccessibility.setTextColor(Color.parseColor(if (accOn) "#5EEAD4" else "#CBD5E1"))
    }
}
