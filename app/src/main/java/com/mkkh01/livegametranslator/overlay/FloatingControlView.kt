package com.mkkh01.livegametranslator.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import com.mkkh01.livegametranslator.util.Logx

/**
 * Small floating control panel shown over the game:
 * pause/resume, show/hide translation, open settings, stop session.
 * There is deliberately no "translate now" button: translation is continuous.
 */
@SuppressLint("ViewConstructor")
class FloatingControlView(
    context: Context,
    private val callbacks: Callbacks,
) : LinearLayout(context) {

    interface Callbacks {
        fun onTogglePause()
        fun onToggleTranslationVisibility()
        fun onOpenSettings()
        fun onStopSession()
    }

    private val density = resources.displayMetrics.density
    private val buttons = LinearLayout(context)
    private val handle: ImageButton
    private val pauseButton: ImageButton
    private val visibilityButton: ImageButton
    private val settingsButton: ImageButton
    private val stopButton: ImageButton

    var isExpanded: Boolean = true
        private set

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(pad(4), pad(4), pad(4), pad(4))
        background = roundedBackground(0xCC11161D.toInt(), 24)

        buttons.orientation = HORIZONTAL
        buttons.gravity = Gravity.CENTER_VERTICAL

        pauseButton = iconButton(android.R.drawable.ic_media_pause, "إيقاف مؤقت") {
            callbacks.onTogglePause()
        }
        visibilityButton = iconButton(android.R.drawable.ic_menu_view, "إظهار/إخفاء الترجمة") {
            callbacks.onToggleTranslationVisibility()
        }
        settingsButton = iconButton(android.R.drawable.ic_menu_preferences, "الإعدادات") {
            callbacks.onOpenSettings()
        }
        stopButton = iconButton(android.R.drawable.ic_menu_close_clear_cancel, "إيقاف") {
            callbacks.onStopSession()
        }

        buttons.addView(pauseButton)
        buttons.addView(visibilityButton)
        buttons.addView(settingsButton)
        buttons.addView(stopButton)

        handle = iconButton(android.R.drawable.ic_menu_sort_by_size, "التحكم") { toggleExpanded() }

        addView(buttons)
        addView(handle)
    }

    private fun toggleExpanded() {
        isExpanded = !isExpanded
        buttons.visibility = if (isExpanded) View.VISIBLE else View.GONE
        Logx.d("floating controls expanded=$isExpanded")
    }

    fun setPaused(paused: Boolean) {
        pauseButton.setImageResource(
            if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
        )
        pauseButton.contentDescription = if (paused) "استئناف" else "إيقاف مؤقت"
    }

    fun setTranslationVisible(visible: Boolean) {
        visibilityButton.alpha = if (visible) 1f else 0.45f
    }

    private fun iconButton(iconRes: Int, description: String, onClick: () -> Unit): ImageButton =
        ImageButton(context).apply {
            setImageResource(iconRes)
            contentDescription = description
            background = roundedBackground(0x33FFFFFF, 18)
            setColorFilter(Color.WHITE)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            val size = pad(30)
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = pad(4) }
            setOnClickListener { onClick() }
        }

    private fun roundedBackground(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(color)
        }

    private fun pad(dp: Int): Int = (dp * density).toInt().coerceAtLeast(1)
}
