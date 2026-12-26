package com.arabgame.translate

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

/**
 * خيارات اللغات المدعومة (تعتمد OCR اللاتينية في ML Kit للمصدر، مع دعم ترجمة متعددة اللغات).
 */
data class LanguageOption(val code: String, val displayName: String)

enum class OverlayPlacement(val code: String) {
    /** عرض الترجمة فوق النص الأصلي مباشرة */
    OVER("over"),
    /** عرض الترجمة أسفل النص الأصلي بدون حجبه */
    BELOW("below");

    companion object {
        fun fromCode(code: String?): OverlayPlacement =
            entries.firstOrNull { it.code == code } ?: OVER
    }
}

enum class EngineMode(val code: String) {
    /** أفضل جودة: Google/MyMemory أونلاين أولاً + ML Kit احتياطي دون إنترنت */
    ONLINE_FIRST("online_first"),
    /** وضع أوفلاين بالكامل باستخدام ML Kit المحلي فقط */
    OFFLINE_ONLY("offline_only");

    companion object {
        fun fromCode(code: String?): EngineMode =
            entries.firstOrNull { it.code == code } ?: ONLINE_FIRST
    }
}

data class HistoryEntry(
    val sourceText: String,
    val translatedText: String,
    val sourceLang: String,
    val targetLang: String,
    val engine: String,
    val timestampMs: Long
)

/**
 * إدارة إعدادات التطبيق (اللغة، محرك الترجمة، حجم الخط، الشفافية، موضع العرض) + سجل الترجمات.
 */
object TranslatorSettings {
    private const val PREFS_NAME = "screen_translator_settings"
    private const val KEY_SOURCE_LANG = "source_lang"
    private const val KEY_TARGET_LANG = "target_lang"
    private const val KEY_FONT_SCALE = "font_scale"
    private const val KEY_BG_OPACITY = "bg_opacity"
    private const val KEY_PLACEMENT = "overlay_placement"
    private const val KEY_ENGINE_MODE = "engine_mode"
    private const val KEY_INTERVAL_MS = "capture_interval_ms"
    private const val KEY_HISTORY = "translation_history_json"

    const val DEFAULT_SOURCE_LANG = "en"
    const val DEFAULT_TARGET_LANG = "ar"
    const val DEFAULT_FONT_SCALE = 1.0f
    const val DEFAULT_BG_OPACITY = 82 // 0..100
    const val DEFAULT_INTERVAL_MS = 420L
    const val MAX_HISTORY = 100

    /** لغات المصدر التي يعمل معها ML Kit Latin OCR بدقة جيدة */
    val sourceLanguages: List<LanguageOption> = listOf(
        LanguageOption("en", "الإنجليزية (EN)"),
        LanguageOption("fr", "الفرنسية (FR)"),
        LanguageOption("de", "الألمانية (DE)"),
        LanguageOption("es", "الإسبانية (ES)"),
        LanguageOption("it", "الإيطالية (IT)"),
        LanguageOption("pt", "البرتغالية (PT)"),
        LanguageOption("tr", "التركية (TR)"),
        LanguageOption("id", "الإندونيسية (ID)"),
        LanguageOption("nl", "الهولندية (NL)")
    )

    /** لغات الهدف المدعومة في الترجمة */
    val targetLanguages: List<LanguageOption> = listOf(
        LanguageOption("ar", "العربية (AR)"),
        LanguageOption("en", "الإنجليزية (EN)"),
        LanguageOption("fr", "الفرنسية (FR)"),
        LanguageOption("es", "الإسبانية (ES)"),
        LanguageOption("de", "الألمانية (DE)"),
        LanguageOption("tr", "التركية (TR)"),
        LanguageOption("it", "الإيطالية (IT)"),
        LanguageOption("pt", "البرتغالية (PT)")
    )

    private var prefs: SharedPreferences? = null
    private val settingsListeners = CopyOnWriteArraySet<() -> Unit>()
    private val historyListeners = CopyOnWriteArraySet<(List<HistoryEntry>) -> Unit>()
    private val historyLock = Any()
    private val historyList = ArrayList<HistoryEntry>()

    @Volatile var sourceLang: String = DEFAULT_SOURCE_LANG
        private set
    @Volatile var targetLang: String = DEFAULT_TARGET_LANG
        private set
    @Volatile var fontScale: Float = DEFAULT_FONT_SCALE
        private set
    @Volatile var bgOpacity: Int = DEFAULT_BG_OPACITY
        private set
    @Volatile var placement: OverlayPlacement = OverlayPlacement.OVER
        private set
    @Volatile var engineMode: EngineMode = EngineMode.ONLINE_FIRST
        private set
    @Volatile var captureIntervalMs: Long = DEFAULT_INTERVAL_MS
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        sourceLang = p.getString(KEY_SOURCE_LANG, DEFAULT_SOURCE_LANG) ?: DEFAULT_SOURCE_LANG
        targetLang = p.getString(KEY_TARGET_LANG, DEFAULT_TARGET_LANG) ?: DEFAULT_TARGET_LANG
        fontScale = p.getFloat(KEY_FONT_SCALE, DEFAULT_FONT_SCALE).coerceIn(0.7f, 1.8f)
        bgOpacity = p.getInt(KEY_BG_OPACITY, DEFAULT_BG_OPACITY).coerceIn(15, 100)
        placement = OverlayPlacement.fromCode(p.getString(KEY_PLACEMENT, OverlayPlacement.OVER.code))
        engineMode = EngineMode.fromCode(p.getString(KEY_ENGINE_MODE, EngineMode.ONLINE_FIRST.code))
        captureIntervalMs = p.getLong(KEY_INTERVAL_MS, DEFAULT_INTERVAL_MS).coerceIn(300L, 2500L)
        loadHistoryLocked(p)
    }

    fun setLanguages(source: String, target: String) {
        val cleanSource = source.trim().lowercase()
        val cleanTarget = target.trim().lowercase()
        if (cleanSource == sourceLang && cleanTarget == targetLang) return
        sourceLang = cleanSource
        targetLang = cleanTarget
        prefs?.edit()
            ?.putString(KEY_SOURCE_LANG, cleanSource)
            ?.putString(KEY_TARGET_LANG, cleanTarget)
            ?.apply()
        notifySettingsChanged()
    }

    fun setFontScale(scale: Float) {
        val clamped = scale.coerceIn(0.7f, 1.8f)
        if (clamped == fontScale) return
        fontScale = clamped
        prefs?.edit()?.putFloat(KEY_FONT_SCALE, clamped)?.apply()
        notifySettingsChanged()
    }

    fun setBgOpacity(opacityPercent: Int) {
        val clamped = opacityPercent.coerceIn(15, 100)
        if (clamped == bgOpacity) return
        bgOpacity = clamped
        prefs?.edit()?.putInt(KEY_BG_OPACITY, clamped)?.apply()
        notifySettingsChanged()
    }

    fun setPlacement(newPlacement: OverlayPlacement) {
        if (newPlacement == placement) return
        placement = newPlacement
        prefs?.edit()?.putString(KEY_PLACEMENT, newPlacement.code)?.apply()
        notifySettingsChanged()
    }

    fun setEngineMode(mode: EngineMode) {
        if (mode == engineMode) return
        engineMode = mode
        prefs?.edit()?.putString(KEY_ENGINE_MODE, mode.code)?.apply()
        notifySettingsChanged()
    }

    fun addSettingsListener(listener: () -> Unit) {
        settingsListeners.add(listener)
    }

    fun removeSettingsListener(listener: () -> Unit) {
        settingsListeners.remove(listener)
    }

    private fun notifySettingsChanged() {
        for (l in settingsListeners) {
            try { l() } catch (_: Exception) {}
        }
    }

    fun addHistoryListener(listener: (List<HistoryEntry>) -> Unit) {
        historyListeners.add(listener)
    }

    fun removeHistoryListener(listener: (List<HistoryEntry>) -> Unit) {
        historyListeners.remove(listener)
    }

    fun getHistory(): List<HistoryEntry> = synchronized(historyLock) {
        ArrayList(historyList)
    }

    fun recordHistory(
        sourceText: String,
        translatedText: String,
        sourceLang: String,
        targetLang: String,
        engine: String
    ) {
        val src = sourceText.trim()
        val dst = translatedText.trim()
        if (src.isBlank() || dst.isBlank()) return
        val snapshot: List<HistoryEntry>
        synchronized(historyLock) {
            // تجنب تكرار آخر نفس السجل مباشرة
            val first = historyList.firstOrNull()
            if (first != null &&
                first.sourceText == src &&
                first.translatedText == dst &&
                first.sourceLang == sourceLang &&
                first.targetLang == targetLang
            ) {
                return
            }
            historyList.add(
                0,
                HistoryEntry(
                    sourceText = src,
                    translatedText = dst,
                    sourceLang = sourceLang,
                    targetLang = targetLang,
                    engine = engine,
                    timestampMs = System.currentTimeMillis()
                )
            )
            while (historyList.size > MAX_HISTORY) {
                historyList.removeAt(historyList.lastIndex)
            }
            saveHistoryLocked()
            snapshot = ArrayList(historyList)
        }
        notifyHistoryChanged(snapshot)
    }

    fun clearHistory() {
        val snapshot: List<HistoryEntry>
        synchronized(historyLock) {
            historyList.clear()
            prefs?.edit()?.remove(KEY_HISTORY)?.apply()
            snapshot = emptyList()
        }
        notifyHistoryChanged(snapshot)
    }

    private fun notifyHistoryChanged(snapshot: List<HistoryEntry>) {
        for (l in historyListeners) {
            try { l(snapshot) } catch (_: Exception) {}
        }
    }

    private fun loadHistoryLocked(p: SharedPreferences) {
        historyList.clear()
        val raw = p.getString(KEY_HISTORY, null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until minOf(arr.length(), MAX_HISTORY)) {
                val obj = arr.optJSONObject(i) ?: continue
                val src = obj.optString("s")
                val dst = obj.optString("t")
                if (src.isNotBlank() && dst.isNotBlank()) {
                    historyList.add(
                        HistoryEntry(
                            sourceText = src,
                            translatedText = dst,
                            sourceLang = obj.optString("sl", DEFAULT_SOURCE_LANG),
                            targetLang = obj.optString("tl", DEFAULT_TARGET_LANG),
                            engine = obj.optString("e", ""),
                            timestampMs = obj.optLong("ts", 0L)
                        )
                    )
                }
            }
        } catch (_: Exception) {}
    }

    private fun saveHistoryLocked() {
        val p = prefs ?: return
        try {
            val arr = JSONArray()
            for (entry in historyList) {
                arr.put(
                    JSONObject()
                        .put("s", entry.sourceText)
                        .put("t", entry.translatedText)
                        .put("sl", entry.sourceLang)
                        .put("tl", entry.targetLang)
                        .put("e", entry.engine)
                        .put("ts", entry.timestampMs)
                )
            }
            p.edit().putString(KEY_HISTORY, arr.toString()).apply()
        } catch (_: Exception) {}
    }

    fun isRtlLanguage(code: String): Boolean {
        return code.lowercase() in setOf("ar", "he", "fa", "ur")
    }

    fun languageDisplayName(code: String, isSource: Boolean): String {
        val list = if (isSource) sourceLanguages else targetLanguages
        return list.firstOrNull { it.code.equals(code, ignoreCase = true) }?.displayName ?: code.uppercase()
    }
}
