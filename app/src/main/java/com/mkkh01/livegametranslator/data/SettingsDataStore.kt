package com.mkkh01.livegametranslator.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "translator_settings",
)

/** Persists [TranslatorSettings] with DataStore (no screenshots, no recognised text). */
class SettingsDataStore(private val context: Context) {

    val settings: Flow<TranslatorSettings> = context.settingsDataStore.data.map { prefs ->
        val defaults = TranslatorSettings()
        TranslatorSettings(
            sourceLanguage = prefs[KEY_SOURCE] ?: defaults.sourceLanguage,
            targetLanguage = prefs[KEY_TARGET] ?: defaults.targetLanguage,
            textSizeSp = prefs[KEY_TEXT_SIZE] ?: defaults.textSizeSp,
            textColorArgb = prefs[KEY_TEXT_COLOR] ?: defaults.textColorArgb,
            backgroundAlpha = prefs[KEY_BG_ALPHA] ?: defaults.backgroundAlpha,
            positionMode = prefs[KEY_POSITION]?.let { runCatching { OverlayPositionMode.valueOf(it) }.getOrNull() }
                ?: defaults.positionMode,
            coverOriginal = prefs[KEY_COVER] ?: defaults.coverOriginal,
            analysisFps = prefs[KEY_FPS] ?: defaults.analysisFps,
            captureScale = prefs[KEY_CAPTURE_SCALE] ?: defaults.captureScale,
            batterySaver = prefs[KEY_BATTERY] ?: defaults.batterySaver,
            engine = prefs[KEY_ENGINE]?.let { runCatching { TranslationEngineType.valueOf(it) }.getOrNull() }
                ?: defaults.engine,
            remoteUrl = prefs[KEY_REMOTE_URL] ?: defaults.remoteUrl,
            remoteApiKey = prefs[KEY_REMOTE_KEY] ?: defaults.remoteApiKey,
            gameMode = prefs[KEY_GAME_MODE] ?: defaults.gameMode,
            diagnosticsLogging = prefs[KEY_DIAGNOSTICS] ?: defaults.diagnosticsLogging,
            showOverlay = prefs[KEY_SHOW_OVERLAY] ?: defaults.showOverlay,
        )
    }

    suspend fun update(transform: (TranslatorSettings) -> TranslatorSettings) {
        context.settingsDataStore.edit { prefs ->
            val current = prefs.toSettings()
            prefs.write(transform(current))
        }
    }

    suspend fun clear() {
        context.settingsDataStore.edit { it.clear() }
    }

    private fun Preferences.toSettings(): TranslatorSettings {
        val defaults = TranslatorSettings()
        return TranslatorSettings(
            sourceLanguage = this[KEY_SOURCE] ?: defaults.sourceLanguage,
            targetLanguage = this[KEY_TARGET] ?: defaults.targetLanguage,
            textSizeSp = this[KEY_TEXT_SIZE] ?: defaults.textSizeSp,
            textColorArgb = this[KEY_TEXT_COLOR] ?: defaults.textColorArgb,
            backgroundAlpha = this[KEY_BG_ALPHA] ?: defaults.backgroundAlpha,
            positionMode = this[KEY_POSITION]?.let { runCatching { OverlayPositionMode.valueOf(it) }.getOrNull() }
                ?: defaults.positionMode,
            coverOriginal = this[KEY_COVER] ?: defaults.coverOriginal,
            analysisFps = this[KEY_FPS] ?: defaults.analysisFps,
            captureScale = this[KEY_CAPTURE_SCALE] ?: defaults.captureScale,
            batterySaver = this[KEY_BATTERY] ?: defaults.batterySaver,
            engine = this[KEY_ENGINE]?.let { runCatching { TranslationEngineType.valueOf(it) }.getOrNull() }
                ?: defaults.engine,
            remoteUrl = this[KEY_REMOTE_URL] ?: defaults.remoteUrl,
            remoteApiKey = this[KEY_REMOTE_KEY] ?: defaults.remoteApiKey,
            gameMode = this[KEY_GAME_MODE] ?: defaults.gameMode,
            diagnosticsLogging = this[KEY_DIAGNOSTICS] ?: defaults.diagnosticsLogging,
            showOverlay = this[KEY_SHOW_OVERLAY] ?: defaults.showOverlay,
        )
    }

    private fun MutablePreferences.write(settings: TranslatorSettings) {
        this[KEY_SOURCE] = settings.sourceLanguage
        this[KEY_TARGET] = settings.targetLanguage
        this[KEY_TEXT_SIZE] = settings.textSizeSp
        this[KEY_TEXT_COLOR] = settings.textColorArgb
        this[KEY_BG_ALPHA] = settings.backgroundAlpha
        this[KEY_POSITION] = settings.positionMode.name
        this[KEY_COVER] = settings.coverOriginal
        this[KEY_FPS] = settings.analysisFps
        this[KEY_CAPTURE_SCALE] = settings.captureScale
        this[KEY_BATTERY] = settings.batterySaver
        this[KEY_ENGINE] = settings.engine.name
        this[KEY_REMOTE_URL] = settings.remoteUrl
        this[KEY_REMOTE_KEY] = settings.remoteApiKey
        this[KEY_GAME_MODE] = settings.gameMode
        this[KEY_DIAGNOSTICS] = settings.diagnosticsLogging
        this[KEY_SHOW_OVERLAY] = settings.showOverlay
    }

    private companion object {
        val KEY_SOURCE = stringPreferencesKey("source_language")
        val KEY_TARGET = stringPreferencesKey("target_language")
        val KEY_TEXT_SIZE = floatPreferencesKey("text_size_sp")
        val KEY_TEXT_COLOR = intPreferencesKey("text_color_argb")
        val KEY_BG_ALPHA = floatPreferencesKey("background_alpha")
        val KEY_POSITION = stringPreferencesKey("position_mode")
        val KEY_COVER = booleanPreferencesKey("cover_original")
        val KEY_FPS = intPreferencesKey("analysis_fps")
        val KEY_CAPTURE_SCALE = intPreferencesKey("capture_scale")
        val KEY_BATTERY = booleanPreferencesKey("battery_saver")
        val KEY_ENGINE = stringPreferencesKey("engine_type")
        val KEY_REMOTE_URL = stringPreferencesKey("remote_url")
        val KEY_REMOTE_KEY = stringPreferencesKey("remote_api_key")
        val KEY_GAME_MODE = booleanPreferencesKey("game_mode")
        val KEY_DIAGNOSTICS = booleanPreferencesKey("diagnostics_logging")
        val KEY_SHOW_OVERLAY = booleanPreferencesKey("show_overlay")
    }
}
