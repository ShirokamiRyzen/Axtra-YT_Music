package io.github.axtraplugins.ryzumi.ytmusic.config

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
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
    val allowOfflineCache: Boolean
        get() = true
    val includeVideosInSearch: Boolean
        get() = true
    val pureYtMusicRadio: Boolean
        get() = true
    val allowNonMusic: Boolean
        get() = true
    val cookie: String?
    val languageCode: String
    val countryCode: String

    fun exportNonAuthSettingsJson(): String? = null
    fun importNonAuthSettingsJson(json: String) = Unit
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

    override var allowOfflineCache: Boolean
        get() = prefs.getBoolean(KEY_OFFLINE_CACHE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_OFFLINE_CACHE, value).apply()
        }

    override var includeVideosInSearch: Boolean
        get() = prefs.getBoolean(KEY_INCLUDE_VIDEOS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_INCLUDE_VIDEOS, value).apply()
        }

    override var pureYtMusicRadio: Boolean
        get() = prefs.getBoolean(KEY_PURE_YT_RADIO, true)
        set(value) {
            prefs.edit().putBoolean(KEY_PURE_YT_RADIO, value).apply()
        }

    override var allowNonMusic: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_NON_MUSIC, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ALLOW_NON_MUSIC, value).apply()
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
        get() {
            val raw = prefs.getString(KEY_LANG, null)?.takeIf { it.isNotBlank() }
                ?: Locale.getDefault().language.ifBlank { "en" }
            return when (raw.lowercase()) {
                "in" -> "id"
                "iw" -> "he"
                "ji" -> "yi"
                else -> raw
            }
        }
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

    var accountName: String?
        get() = prefs.getString(KEY_ACCOUNT_NAME, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_ACCOUNT_NAME).apply()
            else prefs.edit().putString(KEY_ACCOUNT_NAME, cleaned).apply()
        }

    var accountHandle: String?
        get() = prefs.getString(KEY_ACCOUNT_HANDLE, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_ACCOUNT_HANDLE).apply()
            else prefs.edit().putString(KEY_ACCOUNT_HANDLE, cleaned).apply()
        }

    var accountAvatarUrl: String?
        get() = prefs.getString(KEY_ACCOUNT_AVATAR_URL, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_ACCOUNT_AVATAR_URL).apply()
            else prefs.edit().putString(KEY_ACCOUNT_AVATAR_URL, cleaned).apply()
        }

    var lastSyncSummary: String?
        get() = prefs.getString(KEY_LAST_SYNC_SUMMARY, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_LAST_SYNC_SUMMARY).apply()
            else prefs.edit().putString(KEY_LAST_SYNC_SUMMARY, cleaned).apply()
        }

    fun clearAccount() {
        prefs.edit()
            .remove(KEY_COOKIE)
            .remove(KEY_ACCOUNT_NAME)
            .remove(KEY_ACCOUNT_HANDLE)
            .remove(KEY_ACCOUNT_AVATAR_URL)
            .remove(KEY_LAST_SYNC_SUMMARY)
            .apply()
    }

    var lastUpdateCheckMs: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, value).apply()
        }

    var latestReleaseTag: String?
        get() = prefs.getString(KEY_LATEST_RELEASE_TAG, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_LATEST_RELEASE_TAG).apply()
            else prefs.edit().putString(KEY_LATEST_RELEASE_TAG, cleaned).apply()
        }

    var latestReleaseUrl: String?
        get() = prefs.getString(KEY_LATEST_RELEASE_URL, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_LATEST_RELEASE_URL).apply()
            else prefs.edit().putString(KEY_LATEST_RELEASE_URL, cleaned).apply()
        }

    var latestApkUrl: String?
        get() = prefs.getString(KEY_LATEST_APK_URL, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_LATEST_APK_URL).apply()
            else prefs.edit().putString(KEY_LATEST_APK_URL, cleaned).apply()
        }

    var latestReleaseNotes: String?
        get() = prefs.getString(KEY_LATEST_RELEASE_NOTES, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_LATEST_RELEASE_NOTES).apply()
            else prefs.edit().putString(KEY_LATEST_RELEASE_NOTES, cleaned).apply()
        }

    var lastNotifiedReleaseTag: String?
        get() = prefs.getString(KEY_LAST_NOTIFIED_RELEASE_TAG, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(value) {
            val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) prefs.edit().remove(KEY_LAST_NOTIFIED_RELEASE_TAG).apply()
            else prefs.edit().putString(KEY_LAST_NOTIFIED_RELEASE_TAG, cleaned).apply()
        }

    override fun exportNonAuthSettingsJson(): String {
        val obj = JSONObject().apply {
            put(KEY_QUALITY, audioQuality.name)
            put(KEY_STREAM_CLIENT, streamClient.name)
            put(KEY_OFFLINE_CACHE, allowOfflineCache)
            put(KEY_INCLUDE_VIDEOS, includeVideosInSearch)
            put(KEY_PURE_YT_RADIO, pureYtMusicRadio)
            put(KEY_ALLOW_NON_MUSIC, allowNonMusic)
            prefs.getString(KEY_LANG, null)?.takeIf { it.isNotBlank() }?.let { put(KEY_LANG, it) }
            prefs.getString(KEY_COUNTRY, null)?.takeIf { it.isNotBlank() }?.let { put(KEY_COUNTRY, it) }
        }
        return obj.toString()
    }

    override fun importNonAuthSettingsJson(json: String) {
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return
        obj.optString(KEY_QUALITY).takeIf { it.isNotBlank() }?.let { name ->
            runCatching { AudioQuality.valueOf(name) }.getOrNull()?.let { audioQuality = it }
        }
        obj.optString(KEY_STREAM_CLIENT).takeIf { it.isNotBlank() }?.let { name ->
            runCatching { StreamClientPreference.valueOf(name) }.getOrNull()?.let { streamClient = it }
        }
        if (obj.has(KEY_OFFLINE_CACHE)) {
            allowOfflineCache = obj.optBoolean(KEY_OFFLINE_CACHE, true)
        }
        if (obj.has(KEY_INCLUDE_VIDEOS)) {
            includeVideosInSearch = obj.optBoolean(KEY_INCLUDE_VIDEOS, true)
        }
        if (obj.has(KEY_PURE_YT_RADIO)) {
            pureYtMusicRadio = obj.optBoolean(KEY_PURE_YT_RADIO, true)
        }
        if (obj.has(KEY_ALLOW_NON_MUSIC)) {
            allowNonMusic = obj.optBoolean(KEY_ALLOW_NON_MUSIC, true)
        }
        if (obj.has(KEY_LANG)) {
            languageCode = obj.optString(KEY_LANG, "")
        }
        if (obj.has(KEY_COUNTRY)) {
            countryCode = obj.optString(KEY_COUNTRY, "")
        }
    }

    companion object {
        private const val PREFS_NAME = "ytmusic_plugin_prefs"
        private const val KEY_QUALITY = "audio_quality"
        private const val KEY_STREAM_CLIENT = "stream_client"
        private const val KEY_OFFLINE_CACHE = "offline_cache"
        private const val KEY_INCLUDE_VIDEOS = "include_videos_in_search"
        private const val KEY_PURE_YT_RADIO = "pure_yt_music_radio"
        private const val KEY_ALLOW_NON_MUSIC = "allow_non_music"
        private const val KEY_COOKIE = "cookie"
        private const val KEY_ACCOUNT_NAME = "account_name"
        private const val KEY_ACCOUNT_HANDLE = "account_handle"
        private const val KEY_ACCOUNT_AVATAR_URL = "account_avatar_url"
        private const val KEY_LAST_SYNC_SUMMARY = "last_sync_summary"
        private const val KEY_LAST_UPDATE_CHECK_MS = "last_update_check_ms"
        private const val KEY_LATEST_RELEASE_TAG = "latest_release_tag"
        private const val KEY_LATEST_RELEASE_URL = "latest_release_url"
        private const val KEY_LATEST_APK_URL = "latest_apk_url"
        private const val KEY_LATEST_RELEASE_NOTES = "latest_release_notes"
        private const val KEY_LAST_NOTIFIED_RELEASE_TAG = "last_notified_release_tag"
        private const val KEY_LANG = "lang"
        private const val KEY_COUNTRY = "country"
    }
}
