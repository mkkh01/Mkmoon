package com.mkkh01.livegametranslator.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.mkkh01.livegametranslator.data.TranslatorSettings
import com.mkkh01.livegametranslator.util.Logx

/**
 * Owns the two overlay windows: the translation canvas (touch-transparent) and the small
 * floating control panel (touchable, draggable).
 */
class TranslationOverlayManager(private val context: Context) {

    interface Callbacks {
        fun onTogglePause()
        fun onToggleTranslationVisibility()
        fun onOpenSettings()
        fun onStopSession()
    }

    private val main = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density

    private var canvasView: TranslationCanvasView? = null
    private var canvasParams: WindowManager.LayoutParams? = null
    private var controlView: FloatingControlView? = null
    private var controlParams: WindowManager.LayoutParams? = null

    private var attached = false
    private var paused = false
    private var translationVisible = true

    @Volatile
    var callbacks: Callbacks? = null

    fun hasPermission(): Boolean = Settings.canDrawOverlays(context)

    /** Current screen size in pixels (updates after rotation). */
    fun screenSize(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = context.resources.displayMetrics
            metrics.widthPixels to metrics.heightPixels
        }

    fun attach(settings: TranslatorSettings) = runOnMain {
        if (attached) return@runOnMain
        if (!hasPermission()) {
            Logx.w("overlay permission missing; overlay not attached")
            return@runOnMain
        }
        try {
            addCanvasWindow(settings)
            addControlWindow()
            attached = true
        } catch (error: Throwable) {
            Logx.e("failed to attach overlay", error)
            detachNow()
        }
    }

    fun detach() = runOnMain { detachNow() }

    fun isAttached(): Boolean = attached

    fun render(labels: List<PlacedLabel>, settings: TranslatorSettings) = runOnMain {
        val view = canvasView ?: return@runOnMain
        if (!translationVisible || !settings.showOverlay) {
            view.clear()
            return@runOnMain
        }
        view.update(
            newLabels = labels.map { placed ->
                TranslationCanvasView.Label(
                    id = placed.trackId,
                    text = placed.text,
                    rect = RectF(
                        placed.rect.left,
                        placed.rect.top,
                        placed.rect.right,
                        placed.rect.bottom,
                    ),
                    originalRect = RectF(
                        placed.originalRect.left,
                        placed.originalRect.top,
                        placed.originalRect.right,
                        placed.originalRect.bottom,
                    ),
                )
            },
            settings = settings,
        )
    }

    fun clearTranslations() = runOnMain { canvasView?.clear() }

    fun setPaused(value: Boolean) = runOnMain {
        paused = value
        controlView?.setPaused(value)
        if (value) canvasView?.clear()
    }

    fun setTranslationVisible(visible: Boolean) = runOnMain {
        translationVisible = visible
        controlView?.setTranslationVisible(visible)
        if (!visible) canvasView?.clear()
    }

    fun isTranslationVisible(): Boolean = translationVisible

    fun destroy() = runOnMain {
        detachNow()
        canvasView = null
        controlView = null
        callbacks = null
    }

    private fun detachNow() {
        canvasView?.let { view -> runCatching { windowManager.removeView(view) } }
        controlView?.let { view -> runCatching { windowManager.removeView(view) } }
        canvasView = null
        controlView = null
        attached = false
    }

    private fun addCanvasWindow(settings: TranslatorSettings) {
        val view = TranslationCanvasView(context)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_SECURE or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "LGT-translation"
        }
        view.update(emptyList(), settings, force = true)
        windowManager.addView(view, params)
        canvasView = view
        canvasParams = params
    }

    private fun addControlWindow() {
        val view = FloatingControlView(
            context,
            object : FloatingControlView.Callbacks {
                override fun onTogglePause() = callbacks?.onTogglePause() ?: Unit
                override fun onToggleTranslationVisibility() {
                    setTranslationVisible(!translationVisible)
                    callbacks?.onToggleTranslationVisibility()
                }

                override fun onOpenSettings() = callbacks?.onOpenSettings() ?: Unit
                override fun onStopSession() = callbacks?.onStopSession() ?: Unit
            },
        )
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_SECURE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (8 * density).toInt()
            y = (120 * density).toInt()
            title = "LGT-controls"
        }
        attachDragHandler(view, params)
        windowManager.addView(view, params)
        controlView = view
        controlParams = params
        view.setPaused(paused)
        view.setTranslationVisible(translationVisible)
    }

    private fun attachDragHandler(view: View, params: WindowManager.LayoutParams) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    false
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > TOUCH_SLOP_PX || kotlin.math.abs(dy) > TOUCH_SLOP_PX) {
                        params.x = startX - dx
                        params.y = startY + dy
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private companion object {
        const val TOUCH_SLOP_PX = 12
    }
}
