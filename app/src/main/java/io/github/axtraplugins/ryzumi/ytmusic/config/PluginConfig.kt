package io.github.axtraplugins.ryzumi.ytmusic.config

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

enum class AudioQuality {
    AUTO,
    HIGH,
    LOW,
}

enum class StreamClientPreference {
    AUTO,
    ANDROID_VR,
    VISIONOS,
    IOS,
}

interface YtMusicConfig {
    val audioQuality: AudioQuality
    val streamClient: StreamClientPreference
    val cookie: String?
    val languageCode: String
    val countryCode: String
}

class PrefsYtMusicConfig(context: Context) : YtMusicConfig {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var audioQuality: AudioQuality
        get() = prefs.getString(KEY_QUALITY, AudioQuality.AUTO.name)
            ?.let { runCatching { AudioQuality.valueOf(it) }.getOrNull() }
            ?: AudioQuality.AUTO
        set(value) {
            prefs.edit().putString(KEY_QUALITY, value.name).apply()
        }

    override var streamClient: StreamClientPreference
        get() = prefs.getString(KEY_STREAM_CLIENT, StreamClientPreference.AUTO.name)
            ?.let { runCatching { StreamClientPreference.valueOf(it) }.getOrNull() }
            ?: StreamClientPreference.AUTO
        set(value) {
            prefs.edit().putString(KEY_STREAM_CLIENT, value.name).apply()
        }

    override var cookie: String?
        get() = prefs.getString(KEY_COOKIE, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) {
                prefs.edit().remove(KEY_COOKIE).apply()
            } else {
                prefs.edit().putString(KEY_COOKIE, cleaned).apply()
            }
        }

    override var languageCode: String
        get() = prefs.getString(KEY_LANG, null)?.takeIf { it.isNotBlank() }
            ?: Locale.getDefault().language.ifBlank { "en" }
        set(value) {
            val cleaned = value.trim().takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_LANG).apply()
            else prefs.edit().putString(KEY_LANG, cleaned).apply()
        }

    override var countryCode: String
        get() = prefs.getString(KEY_COUNTRY, null)?.takeIf { it.isNotBlank() }
            ?: Locale.getDefault().country.ifBlank { "US" }
        set(value) {
            val cleaned = value.trim().takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_COUNTRY).apply()
            else prefs.edit().putString(KEY_COUNTRY, cleaned).apply()
        }

    companion object {
        private const val PREFS_NAME = "ytmusic_plugin_prefs"
        private const val KEY_QUALITY = "audio_quality"
        private const val KEY_STREAM_CLIENT = "stream_client"
        private const val KEY_COOKIE = "cookie"
        private const val KEY_LANG = "lang"
        private const val KEY_COUNTRY = "country"
    }
}
