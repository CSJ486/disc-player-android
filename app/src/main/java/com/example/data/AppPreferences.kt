package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.discSettingsDataStore by preferencesDataStore(name = "disc_player_settings")

enum class ThemeMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    SYSTEM("System")
}

enum class AspectRatioMode(val label: String) {
    FIT("Fit"),
    FILL("Fill"),
    ZOOM("Zoom"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3")
}

data class PlayerSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val hardwareDecoding: Boolean = true,
    val softwareFallback: Boolean = true,
    val defaultAspectRatio: AspectRatioMode = AspectRatioMode.FIT,
    val subtitlesEnabled: Boolean = true,
    val preferredSubtitleLang: String = "en",
    val audioBoostEnabled: Boolean = false,
    val resumePlayback: Boolean = true,
    val defaultPlaybackSpeed: Float = 1.0f
)

class AppPreferences(private val context: Context) {
    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val HW_DECODING = booleanPreferencesKey("hw_decoding")
        val SW_FALLBACK = booleanPreferencesKey("sw_fallback")
        val ASPECT_RATIO = stringPreferencesKey("default_aspect_ratio")
        val SUBTITLES_ENABLED = booleanPreferencesKey("subtitles_enabled")
        val SUBTITLE_LANG = stringPreferencesKey("preferred_subtitle_lang")
        val AUDIO_BOOST = booleanPreferencesKey("audio_boost")
        val RESUME_PLAYBACK = booleanPreferencesKey("resume_playback")
        val PLAYBACK_SPEED = floatPreferencesKey("default_playback_speed")
    }

    val settingsFlow: Flow<PlayerSettings> = context.discSettingsDataStore.data.map { prefs ->
        PlayerSettings(
            themeMode = runCatching { ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name) }.getOrDefault(ThemeMode.DARK),
            hardwareDecoding = prefs[Keys.HW_DECODING] ?: true,
            softwareFallback = prefs[Keys.SW_FALLBACK] ?: true,
            defaultAspectRatio = runCatching { AspectRatioMode.valueOf(prefs[Keys.ASPECT_RATIO] ?: AspectRatioMode.FIT.name) }.getOrDefault(AspectRatioMode.FIT),
            subtitlesEnabled = prefs[Keys.SUBTITLES_ENABLED] ?: true,
            preferredSubtitleLang = prefs[Keys.SUBTITLE_LANG] ?: "en",
            audioBoostEnabled = prefs[Keys.AUDIO_BOOST] ?: false,
            resumePlayback = prefs[Keys.RESUME_PLAYBACK] ?: true,
            defaultPlaybackSpeed = prefs[Keys.PLAYBACK_SPEED] ?: 1.0f
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.discSettingsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setHardwareDecoding(enabled: Boolean) {
        context.discSettingsDataStore.edit { it[Keys.HW_DECODING] = enabled }
    }

    suspend fun setSoftwareFallback(enabled: Boolean) {
        context.discSettingsDataStore.edit { it[Keys.SW_FALLBACK] = enabled }
    }

    suspend fun setDefaultAspectRatio(ratio: AspectRatioMode) {
        context.discSettingsDataStore.edit { it[Keys.ASPECT_RATIO] = ratio.name }
    }

    suspend fun setSubtitlesEnabled(enabled: Boolean) {
        context.discSettingsDataStore.edit { it[Keys.SUBTITLES_ENABLED] = enabled }
    }

    suspend fun setPreferredSubtitleLang(lang: String) {
        context.discSettingsDataStore.edit { it[Keys.SUBTITLE_LANG] = lang }
    }

    suspend fun setAudioBoostEnabled(enabled: Boolean) {
        context.discSettingsDataStore.edit { it[Keys.AUDIO_BOOST] = enabled }
    }

    suspend fun setResumePlayback(enabled: Boolean) {
        context.discSettingsDataStore.edit { it[Keys.RESUME_PLAYBACK] = enabled }
    }

    suspend fun setDefaultPlaybackSpeed(speed: Float) {
        context.discSettingsDataStore.edit { it[Keys.PLAYBACK_SPEED] = speed.coerceIn(0.5f, 2.0f) }
    }
}
