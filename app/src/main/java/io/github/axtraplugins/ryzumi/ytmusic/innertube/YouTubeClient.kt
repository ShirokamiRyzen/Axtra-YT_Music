package io.github.axtraplugins.ryzumi.ytmusic.innertube

import org.json.JSONObject

/**
 * InnerTube client profiles modeled after ArchiveTune's working YouTube Music client list.
 *
 * Catalog endpoints (search, browse, next) use [WEB_REMIX].
 * Audio stream resolution uses direct-URL clients ([ANDROID_VR_1_65_10], [VISIONOS], [IOS], ...)
 * that return plain-HTTP range-readable streams without signature ciphers or custom headers,
 * as required by Axtra MP's `NetStream` contract.
 */
data class YouTubeClient(
    val key: String,
    val clientName: String,
    val clientVersion: String,
    val clientId: String,
    val userAgent: String,
    val apiBaseUrl: String,
    val origin: String? = null,
    val referer: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val androidSdkVersion: Int? = null,
    val supportsCookies: Boolean = false,
) {
    fun buildContextJson(hl: String, gl: String, visitorData: String?): JSONObject {
        val clientObj = JSONObject().apply {
            put("clientName", clientName)
            put("clientVersion", clientVersion)
            put("hl", hl)
            put("gl", gl)
            osName?.let { put("osName", it) }
            osVersion?.let { put("osVersion", it) }
            deviceMake?.let { put("deviceMake", it) }
            deviceModel?.let { put("deviceModel", it) }
            androidSdkVersion?.let { put("androidSdkVersion", it) }
            if (!visitorData.isNullOrBlank()) {
                put("visitorData", visitorData)
            }
        }
        return JSONObject().apply {
            put("client", clientObj)
        }
    }

    companion object {
        const val API_MUSIC = "https://music.youtube.com/youtubei/v1/"
        const val API_YOUTUBEI = "https://youtubei.googleapis.com/youtubei/v1/"
        const val API_WWW = "https://www.youtube.com/youtubei/v1/"

        val WEB_REMIX = YouTubeClient(
            key = "WEB_REMIX",
            clientName = "WEB_REMIX",
            clientVersion = "1.20260707.12.00",
            clientId = "67",
            userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0",
            apiBaseUrl = API_MUSIC,
            origin = "https://music.youtube.com",
            referer = "https://music.youtube.com/",
            supportsCookies = true,
        )

        val ANDROID_MUSIC = YouTubeClient(
            key = "ANDROID_MUSIC@7.29.52",
            clientName = "ANDROID_MUSIC",
            clientVersion = "7.29.52",
            clientId = "21",
            userAgent = "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14; en_US; Pixel 8 Build/UQ1A.240205.004) gzip",
            apiBaseUrl = API_MUSIC,
            origin = "https://music.youtube.com",
            referer = "https://music.youtube.com/",
            osName = "Android",
            osVersion = "14",
            deviceMake = "Google",
            deviceModel = "Pixel 8",
            androidSdkVersion = 34,
            supportsCookies = true,
        )

        val ANDROID_VR_1_65_10 = YouTubeClient(
            key = "ANDROID_VR@1.65.10",
            clientName = "ANDROID_VR",
            clientVersion = "1.65.10",
            clientId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            apiBaseUrl = API_YOUTUBEI,
            osName = "Android",
            osVersion = "12L",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            androidSdkVersion = 32,
        )

        val VISIONOS = YouTubeClient(
            key = "VISIONOS@0.1",
            clientName = "VISIONOS",
            clientVersion = "0.1",
            clientId = "101",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15",
            apiBaseUrl = API_YOUTUBEI,
            osName = "visionOS",
            osVersion = "1.3.21O771",
            deviceMake = "Apple",
            deviceModel = "RealityDevice14,1",
        )

        val ANDROID_VR_1_61_48 = YouTubeClient(
            key = "ANDROID_VR@1.61.48",
            clientName = "ANDROID_VR",
            clientVersion = "1.61.48",
            clientId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/132.0.6808.3)",
            apiBaseUrl = API_YOUTUBEI,
            osName = "Android",
            osVersion = "12",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            androidSdkVersion = 32,
        )

        val IOS = YouTubeClient(
            key = "IOS@21.26.4",
            clientName = "IOS",
            clientVersion = "21.26.4",
            clientId = "5",
            userAgent = "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2;)",
            apiBaseUrl = API_YOUTUBEI,
            osName = "iPhone",
            osVersion = "18.3.2.22D82",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
        )

        val ANDROID_VR_NO_AUTH = YouTubeClient(
            key = "ANDROID_VR@1.37",
            clientName = "ANDROID_VR",
            clientVersion = "1.37",
            clientId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.37 (Linux; U; Android 12; en_US; Quest 3; Build/SQ3A.220605.009.A1; Cronet/107.0.5284.2)",
            apiBaseUrl = API_YOUTUBEI,
            osName = "Android",
            osVersion = "12",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            androidSdkVersion = 32,
        )

        val TVHTML5_SIMPLY = YouTubeClient(
            key = "TVHTML5_SIMPLY@1.0",
            clientName = "TVHTML5_SIMPLY",
            clientVersion = "1.0",
            clientId = "75",
            userAgent = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
            apiBaseUrl = API_WWW,
            origin = "https://www.youtube.com",
            referer = "https://www.youtube.com/tv",
        )

        val DEFAULT_STREAM_CLIENTS: List<YouTubeClient> = listOf(
            VISIONOS,
            ANDROID_VR_1_65_10,
            ANDROID_VR_1_61_48,
            IOS,
            ANDROID_VR_NO_AUTH,
            TVHTML5_SIMPLY,
        )
    }
}

object SearchParams {
    const val SONGS = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
    const val VIDEOS = "EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"
    const val ALBUMS = "EgWKAQIYAWoKEAkQChAFEAMQBA%3D%3D"
    const val ARTISTS = "EgWKAQIgAWoKEAkQChAFEAMQBA%3D%3D"
    const val COMMUNITY_PLAYLISTS = "EgeKAQQoAEABagoQAxAEEAoQCRAF"
    const val FEATURED_PLAYLISTS = "EgeKAQQoADgBagwQDhAKEAMQBRAJEAQ%3D"
}
