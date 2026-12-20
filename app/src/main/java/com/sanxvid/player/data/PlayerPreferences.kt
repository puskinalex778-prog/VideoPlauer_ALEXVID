package com.sanxvid.player.data

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import com.sanxvid.player.model.HistoryItem
import com.sanxvid.player.model.LocalVideo
import com.sanxvid.player.model.SortOrder
import com.sanxvid.player.model.StreamItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class PlayerPreferences(context: Context) {

    private val prefs = context.getSharedPreferences("sanxvid_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_POSITIONS = "playback_positions"
        private const val KEY_STREAMS = "saved_streams"
        private const val KEY_HISTORY = "watch_history"
        private const val KEY_SORT = "sort_order"

        // Playback
        private const val KEY_RESUME_PLAYBACK = "resume_playback"
        private const val KEY_AUTO_PLAY_NEXT = "auto_play_next"
        private const val KEY_DEFAULT_SPEED = "default_speed"
        private const val KEY_SEEK_STEP_SEC = "seek_step_sec"
        private const val KEY_REMOTE_SEEK_STEP_SEC = "remote_seek_step_sec"
        private const val KEY_TV_MODE = "tv_mode" // 0=Auto, 1=Always On, 2=Off
        private const val KEY_UI_SCALE_PERCENT = "ui_scale_percent" // 0=Auto, 100, 115, 130, 150, 175
        private const val KEY_CAMRIP_MODE = "camrip_mode_enabled" // "Экранка" 90s cinema silhouette overlay
        private const val KEY_SCREENSAVER_MINUTES = "screensaver_minutes" // 0=Off, default 5
        private const val KEY_SCREENSAVER_STYLE = "screensaver_style" // 0=Random, 1=Fish, 2=Broken+Roach, 3=Cinema
        private const val KEY_LAST_SCREENSAVER = "last_screensaver_shown" // -1=none, 0=Fish, 1=Broken+Roach, 2=Cinema
        private const val KEY_ORIENTATION_MODE = "orientation_mode" // 0=Auto, 1=Landscape, 2=Portrait, 3=System
        private const val KEY_DEFAULT_ASPECT = "default_aspect_index" // 0..5
        private const val KEY_BACKGROUND_PLAY = "background_play"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"

        // Video & Decoder
        private const val KEY_HW_DECODE = "hw_decode_mode" // 0=Auto, 1=Full, 2=Software
        private const val KEY_DEINTERLACE = "deinterlace_mode" // 0=Auto, 1=Off, 2=On

        // Audio
        private const val KEY_VOLUME_BOOST = "volume_boost_200"
        private const val KEY_AUDIO_TIME_STRETCH = "audio_time_stretch"
        private const val KEY_AUDIO_DELAY_MS = "audio_delay_ms"
        private const val KEY_AUDIO_OUTPUT = "audio_output_mode" // 0=AudioTrack, 1=OpenSL ES
        private const val KEY_AUDIO_PASSTHROUGH = "audio_passthrough" // HDMI AC3/DTS/EAC3 bitstream
        private const val KEY_AUDIO_DSP_MODE = "audio_dsp_mode" // 0=Off, 1=Night Compressor, 2=Voice Boost, 3=NormVol, 4=3D Spatial
        private const val KEY_VISUALIZER_MODE = "audio_visualizer_mode" // 0=Off, 1=Neon Spectrum, 2=Cosmic Warp

        // Gestures & HUD
        private const val KEY_GESTURE_BRIGHTNESS = "gesture_brightness"
        private const val KEY_GESTURE_VOLUME = "gesture_volume"
        private const val KEY_GESTURE_SEEK = "gesture_seek"
        private const val KEY_GESTURE_DOUBLE_TAP = "gesture_double_tap"
        private const val KEY_GESTURE_LONG_PRESS_2X = "gesture_long_press_2x"
        private const val KEY_HUD_TIMEOUT_SEC = "hud_timeout_sec" // 2, 4, 6, 10, 0=never

        // Subtitles
        private const val KEY_SUB_AUTO_LOAD = "subtitle_auto_load"
        private const val KEY_SUB_SIZE = "subtitle_rel_size" // 20=small, 16=normal, 13=large, 10=huge
        private const val KEY_SUB_COLOR = "subtitle_color" // 16777215=white, 16776960=yellow, 65535=cyan, 65280=green
        private const val KEY_SUB_ENCODING = "subtitle_encoding" // ""=UTF-8/Auto, "CP1251", "ISO-8859-1", "UTF-16"
        private const val KEY_SUB_BG_OPACITY = "subtitle_bg_opacity" // 0, 96, 200

        // Network
        private const val KEY_NETWORK_CACHE = "network_cache_ms"
        private const val KEY_HTTP_RECONNECT = "http_reconnect"
        private const val KEY_DEFAULT_USER_AGENT = "default_user_agent"

        // Screenshots & Review
        private const val KEY_SCREENSHOT_FORMAT = "screenshot_format" // "PNG" or "JPEG"
        private const val KEY_SCREENSHOT_FLASH = "screenshot_flash"

        // Gallery Imports & Cache
        private const val KEY_GALLERY_VIDEOS = "gallery_added_videos"
        private const val KEY_AUTO_CLEAR_CACHE = "auto_clear_cache"

        // Pro Features: Bookmarks, Equalizer, IPTV, Clock/Battery
        private const val KEY_BOOKMARKS = "video_bookmarks"
        private const val KEY_EQ_ENABLED = "eq_enabled"
        private const val KEY_EQ_PRESET = "eq_preset"
        private const val KEY_EQ_PREAMP = "eq_preamp"
        private const val KEY_EQ_BANDS = "eq_bands"
        private const val KEY_LAST_IPTV_URL = "last_iptv_url"
        private const val KEY_SHOW_CLOCK_BATTERY = "show_clock_battery"

        private const val MAX_HISTORY = 40
    }

    // --- Playback Positions ---

    fun savePosition(key: String, positionMs: Long, durationMs: Long) {
        val obj = loadPositionsJson()
        if (durationMs > 0 && positionMs > durationMs - 5000L) {
            obj.remove(key)
        } else if (positionMs > 3000L) {
            obj.put(key, positionMs)
        }
        prefs.edit().putString(KEY_POSITIONS, obj.toString()).apply()
    }

    fun getPosition(key: String): Long {
        return loadPositionsJson().optLong(key, 0L)
    }

    private fun loadPositionsJson(): JSONObject {
        val raw = prefs.getString(KEY_POSITIONS, null) ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    // --- History ---

    fun addToHistory(item: HistoryItem) {
        val list = getHistory().toMutableList()
        list.removeAll { it.uriString == item.uriString }
        list.add(0, item)
        val trimmed = if (list.size > MAX_HISTORY) list.subList(0, MAX_HISTORY) else list
        val arr = JSONArray()
        for (h in trimmed) {
            arr.put(
                JSONObject().apply {
                    put("uri", h.uriString)
                    put("title", h.title)
                    put("online", h.isOnline)
                    put("pos", h.positionMs)
                    put("dur", h.durationMs)
                    put("ts", h.timestamp)
                    put("ua", h.userAgent)
                    put("ref", h.referer)
                }
            )
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun getHistory(): List<HistoryItem> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val result = mutableListOf<HistoryItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                result.add(
                    HistoryItem(
                        uriString = o.optString("uri"),
                        title = o.optString("title"),
                        isOnline = o.optBoolean("online", false),
                        positionMs = o.optLong("pos", 0L),
                        durationMs = o.optLong("dur", 0L),
                        timestamp = o.optLong("ts", 0L),
                        userAgent = o.optString("ua", ""),
                        referer = o.optString("ref", "")
                    )
                )
            }
            result
        }.getOrDefault(emptyList())
    }

    fun clearHistory() {
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    // --- Saved Online Streams ---

    fun getStreams(): List<StreamItem> {
        val userStreams = loadUserStreams()
        val defaults = listOf(
            StreamItem(
                id = "demo_hls_bbb",
                title = "Big Buck Bunny (Тест HLS потока)",
                url = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8",
                isBuiltIn = true
            ),
            StreamItem(
                id = "demo_mp4_sintel",
                title = "Sintel Trailer (Тест HD MP4)",
                url = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/Sintel.mp4",
                isBuiltIn = true
            )
        )
        return userStreams + defaults
    }

    fun saveStream(title: String, url: String, userAgent: String = "", referer: String = "") {
        val current = loadUserStreams().toMutableList()
        current.removeAll { it.url == url }
        current.add(
            0,
            StreamItem(
                id = UUID.randomUUID().toString(),
                title = title.ifBlank { url.substringAfterLast('/').substringBefore('?').ifBlank { "Онлайн поток" } },
                url = url,
                userAgent = userAgent,
                referer = referer,
                isBuiltIn = false
            )
        )
        persistUserStreams(current)
    }

    fun deleteStream(id: String) {
        val current = loadUserStreams().toMutableList()
        current.removeAll { it.id == id }
        persistUserStreams(current)
    }

    private fun loadUserStreams(): List<StreamItem> {
        val raw = prefs.getString(KEY_STREAMS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val result = mutableListOf<StreamItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                result.add(
                    StreamItem(
                        id = o.optString("id"),
                        title = o.optString("title"),
                        url = o.optString("url"),
                        userAgent = o.optString("ua", ""),
                        referer = o.optString("ref", ""),
                        isBuiltIn = false
                    )
                )
            }
            result
        }.getOrDefault(emptyList())
    }

    private fun persistUserStreams(list: List<StreamItem>) {
        val arr = JSONArray()
        for (s in list) {
            arr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("title", s.title)
                    put("url", s.url)
                    put("ua", s.userAgent)
                    put("ref", s.referer)
                }
            )
        }
        prefs.edit().putString(KEY_STREAMS, arr.toString()).apply()
    }

    // --- Library ---

    var sortOrder: SortOrder
        get() = runCatching {
            SortOrder.valueOf(prefs.getString(KEY_SORT, SortOrder.DATE_DESC.name) ?: SortOrder.DATE_DESC.name)
        }.getOrDefault(SortOrder.DATE_DESC)
        set(value) = prefs.edit().putString(KEY_SORT, value.name).apply()

    // --- Playback Settings ---

    var resumePlayback: Boolean
        get() = prefs.getBoolean(KEY_RESUME_PLAYBACK, true)
        set(value) = prefs.edit().putBoolean(KEY_RESUME_PLAYBACK, value).apply()

    var autoPlayNext: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PLAY_NEXT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_PLAY_NEXT, value).apply()

    var defaultSpeed: Float
        get() = prefs.getFloat(KEY_DEFAULT_SPEED, 1.0f).coerceIn(0.25f, 3.0f)
        set(value) = prefs.edit().putFloat(KEY_DEFAULT_SPEED, value.coerceIn(0.25f, 3.0f)).apply()

    var seekStepSeconds: Int
        get() = prefs.getInt(KEY_SEEK_STEP_SEC, 10).coerceIn(3, 120)
        set(value) = prefs.edit().putInt(KEY_SEEK_STEP_SEC, value.coerceIn(3, 120)).apply()

    var remoteSeekStepSeconds: Int
        get() = prefs.getInt(KEY_REMOTE_SEEK_STEP_SEC, 30).coerceIn(5, 300)
        set(value) = prefs.edit().putInt(KEY_REMOTE_SEEK_STEP_SEC, value.coerceIn(5, 300)).apply()

    // 0 = Auto-detect TV, 1 = Force TV Mode On, 2 = Off
    var tvMode: Int
        get() = prefs.getInt(KEY_TV_MODE, 0).coerceIn(0, 2)
        set(value) = prefs.edit().putInt(KEY_TV_MODE, value.coerceIn(0, 2)).apply()

    // UI scale for icons & text: 0 = Auto (100% phone / 135% TV), or explicit 100..175
    var uiScalePercent: Int
        get() = prefs.getInt(KEY_UI_SCALE_PERCENT, 0)
        set(value) = prefs.edit().putInt(KEY_UI_SCALE_PERCENT, value).apply()

    fun getEffectiveUiScale(context: Context): Float {
        return when {
            uiScalePercent in 80..200 -> uiScalePercent / 100f
            isTvModeEffective(context) -> 1.35f
            else -> 1.0f
        }
    }

    // "Экранка" (90s pirate cinema silhouette mode — persists until turned off)
    var camripModeEnabled: Boolean
        get() = prefs.getBoolean(KEY_CAMRIP_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_CAMRIP_MODE, value).apply()

    // TV Screensaver timeout in minutes (0 = Off, default = 5 min)
    var screensaverTimeoutMinutes: Int
        get() = prefs.getInt(KEY_SCREENSAVER_MINUTES, 5).coerceIn(0, 60)
        set(value) = prefs.edit().putInt(KEY_SCREENSAVER_MINUTES, value.coerceIn(0, 60)).apply()

    // 0 = Random (all 5), 1 = Fish, 2 = Broken+Roach, 3 = Cinema, 4 = Matrix, 5 = Cosmic Neon
    var screensaverStyle: Int
        get() = prefs.getInt(KEY_SCREENSAVER_STYLE, 0).coerceIn(0, 5)
        set(value) = prefs.edit().putInt(KEY_SCREENSAVER_STYLE, value.coerceIn(0, 5)).apply()

    /**
     * Picks the next screensaver mode (0=FISH, 1=BROKEN_ROACH, 2=CINEMA, 3=MATRIX, 4=COSMOS_NEON).
     * In Random mode, avoids repeating the same screensaver twice in a row.
     */
    fun pickNextScreensaverIndex(): Int {
        return when (screensaverStyle) {
            1 -> 0
            2 -> 1
            3 -> 2
            4 -> 3
            5 -> 4
            else -> {
                val last = prefs.getInt(KEY_LAST_SCREENSAVER, -1)
                val candidates = listOf(0, 1, 2, 3, 4).filter { it != last }
                val next = candidates[kotlin.random.Random.nextInt(candidates.size)]
                prefs.edit().putInt(KEY_LAST_SCREENSAVER, next).apply()
                next
            }
        }
    }

    fun isTvModeEffective(context: Context): Boolean {
        return when (tvMode) {
            1 -> true
            2 -> false
            else -> isTvHardware(context)
        }
    }

    fun isTvHardware(context: Context): Boolean {
        val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        return pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
    }

    var orientationMode: Int
        get() = prefs.getInt(KEY_ORIENTATION_MODE, 0)
        set(value) = prefs.edit().putInt(KEY_ORIENTATION_MODE, value).apply()

    var defaultAspectIndex: Int
        get() = prefs.getInt(KEY_DEFAULT_ASPECT, 0).coerceIn(0, 5)
        set(value) = prefs.edit().putInt(KEY_DEFAULT_ASPECT, value.coerceIn(0, 5)).apply()

    var backgroundPlay: Boolean
        get() = prefs.getBoolean(KEY_BACKGROUND_PLAY, false)
        set(value) = prefs.edit().putBoolean(KEY_BACKGROUND_PLAY, value).apply()

    var keepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_KEEP_SCREEN_ON, true)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, value).apply()

    // --- Video & Decoder ---

    var hwDecodingMode: Int
        get() = prefs.getInt(KEY_HW_DECODE, 0)
        set(value) = prefs.edit().putInt(KEY_HW_DECODE, value).apply()

    var deinterlaceMode: Int
        get() = prefs.getInt(KEY_DEINTERLACE, 0)
        set(value) = prefs.edit().putInt(KEY_DEINTERLACE, value).apply()

    // --- Audio ---

    var volumeBoostEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOLUME_BOOST, true)
        set(value) = prefs.edit().putBoolean(KEY_VOLUME_BOOST, value).apply()

    var audioTimeStretch: Boolean
        get() = prefs.getBoolean(KEY_AUDIO_TIME_STRETCH, true)
        set(value) = prefs.edit().putBoolean(KEY_AUDIO_TIME_STRETCH, value).apply()

    var defaultAudioDelayMs: Int
        get() = prefs.getInt(KEY_AUDIO_DELAY_MS, 0).coerceIn(-1000, 1000)
        set(value) = prefs.edit().putInt(KEY_AUDIO_DELAY_MS, value.coerceIn(-1000, 1000)).apply()

    // 0 = AudioTrack (modern HD/TV), 1 = OpenSL ES (legacy compatibility)
    var audioOutputMode: Int
        get() = prefs.getInt(KEY_AUDIO_OUTPUT, 0).coerceIn(0, 1)
        set(value) = prefs.edit().putInt(KEY_AUDIO_OUTPUT, value.coerceIn(0, 1)).apply()

    // HDMI digital passthrough (AC3 / E-AC3 / DTS / TrueHD bitstream for TV receivers)
    var audioPassthrough: Boolean
        get() = prefs.getBoolean(KEY_AUDIO_PASSTHROUGH, false)
        set(value) = prefs.edit().putBoolean(KEY_AUDIO_PASSTHROUGH, value).apply()

    // 0 = Off, 1 = Night Mode (Dynamic Compressor), 2 = Voice/Dialogue Boost, 3 = Volume Normalizer, 4 = 3D Spatializer
    var audioDspMode: Int
        get() = prefs.getInt(KEY_AUDIO_DSP_MODE, 0).coerceIn(0, 4)
        set(value) = prefs.edit().putInt(KEY_AUDIO_DSP_MODE, value.coerceIn(0, 4)).apply()

    // Live audio visualizer inside player: 0 = Off, 1 = Neon Spectrum, 2 = Cosmic Warp
    var audioVisualizerMode: Int
        get() = prefs.getInt(KEY_VISUALIZER_MODE, 0).coerceIn(0, 2)
        set(value) = prefs.edit().putInt(KEY_VISUALIZER_MODE, value.coerceIn(0, 2)).apply()

    // --- Gestures & HUD ---

    var gestureBrightness: Boolean
        get() = prefs.getBoolean(KEY_GESTURE_BRIGHTNESS, true)
        set(value) = prefs.edit().putBoolean(KEY_GESTURE_BRIGHTNESS, value).apply()

    var gestureVolume: Boolean
        get() = prefs.getBoolean(KEY_GESTURE_VOLUME, true)
        set(value) = prefs.edit().putBoolean(KEY_GESTURE_VOLUME, value).apply()

    var gestureSeek: Boolean
        get() = prefs.getBoolean(KEY_GESTURE_SEEK, true)
        set(value) = prefs.edit().putBoolean(KEY_GESTURE_SEEK, value).apply()

    var gestureDoubleTap: Boolean
        get() = prefs.getBoolean(KEY_GESTURE_DOUBLE_TAP, true)
        set(value) = prefs.edit().putBoolean(KEY_GESTURE_DOUBLE_TAP, value).apply()

    var gestureLongPress2x: Boolean
        get() = prefs.getBoolean(KEY_GESTURE_LONG_PRESS_2X, true)
        set(value) = prefs.edit().putBoolean(KEY_GESTURE_LONG_PRESS_2X, value).apply()

    var hudTimeoutSeconds: Int
        get() = prefs.getInt(KEY_HUD_TIMEOUT_SEC, 4)
        set(value) = prefs.edit().putInt(KEY_HUD_TIMEOUT_SEC, value).apply()

    // --- Subtitles ---

    var subtitleAutoLoad: Boolean
        get() = prefs.getBoolean(KEY_SUB_AUTO_LOAD, true)
        set(value) = prefs.edit().putBoolean(KEY_SUB_AUTO_LOAD, value).apply()

    // LibVLC freetype-rel-fontsize: smaller number = larger font! (20=small, 16=normal, 13=large, 10=huge)
    var subtitleRelFontSize: Int
        get() = prefs.getInt(KEY_SUB_SIZE, 16)
        set(value) = prefs.edit().putInt(KEY_SUB_SIZE, value).apply()

    // LibVLC freetype-color decimal RGB (16777215 = white, 16776960 = yellow, 65535 = cyan, 65280 = green)
    var subtitleColor: Int
        get() = prefs.getInt(KEY_SUB_COLOR, 16777215)
        set(value) = prefs.edit().putInt(KEY_SUB_COLOR, value).apply()

    var subtitleEncoding: String
        get() = prefs.getString(KEY_SUB_ENCODING, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SUB_ENCODING, value).apply()

    var subtitleBgOpacity: Int
        get() = prefs.getInt(KEY_SUB_BG_OPACITY, 96).coerceIn(0, 255)
        set(value) = prefs.edit().putInt(KEY_SUB_BG_OPACITY, value.coerceIn(0, 255)).apply()

    // --- Network ---

    var networkCachingMs: Int
        get() = prefs.getInt(KEY_NETWORK_CACHE, 2000)
        set(value) = prefs.edit().putInt(KEY_NETWORK_CACHE, value.coerceIn(500, 10000)).apply()

    var httpReconnect: Boolean
        get() = prefs.getBoolean(KEY_HTTP_RECONNECT, true)
        set(value) = prefs.edit().putBoolean(KEY_HTTP_RECONNECT, value).apply()

    var defaultUserAgent: String
        get() = prefs.getString(KEY_DEFAULT_USER_AGENT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEFAULT_USER_AGENT, value).apply()

    // --- Screenshots ---

    var screenshotFormat: String
        get() = prefs.getString(KEY_SCREENSHOT_FORMAT, "PNG") ?: "PNG"
        set(value) = prefs.edit().putString(KEY_SCREENSHOT_FORMAT, value).apply()

    var screenshotFlash: Boolean
        get() = prefs.getBoolean(KEY_SCREENSHOT_FLASH, true)
        set(value) = prefs.edit().putBoolean(KEY_SCREENSHOT_FLASH, value).apply()

    // --- Cache ---

    var autoClearCache: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CLEAR_CACHE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CLEAR_CACHE, value).apply()

    // --- Clock & Battery Overlay ---

    var showClockBattery: Boolean
        get() = prefs.getBoolean(KEY_SHOW_CLOCK_BATTERY, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_CLOCK_BATTERY, value).apply()

    // --- Equalizer ---

    var eqEnabled: Boolean
        get() = prefs.getBoolean(KEY_EQ_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_EQ_ENABLED, value).apply()

    var eqPresetIndex: Int
        get() = prefs.getInt(KEY_EQ_PRESET, -1)
        set(value) = prefs.edit().putInt(KEY_EQ_PRESET, value).apply()

    var eqPreamp: Float
        get() = prefs.getFloat(KEY_EQ_PREAMP, 0f).coerceIn(-20f, 20f)
        set(value) = prefs.edit().putFloat(KEY_EQ_PREAMP, value.coerceIn(-20f, 20f)).apply()

    fun getEqBands(bandCount: Int): FloatArray {
        val raw = prefs.getString(KEY_EQ_BANDS, null) ?: return FloatArray(bandCount) { 0f }
        val parts = raw.split(",")
        return FloatArray(bandCount) { i ->
            parts.getOrNull(i)?.toFloatOrNull()?.coerceIn(-20f, 20f) ?: 0f
        }
    }

    fun saveEqBands(bands: FloatArray) {
        prefs.edit().putString(KEY_EQ_BANDS, bands.joinToString(",")).apply()
    }

    // --- IPTV ---

    var lastIptvUrl: String
        get() = prefs.getString(KEY_LAST_IPTV_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_IPTV_URL, value).apply()

    // --- Video Bookmarks (Timecodes for film review) ---

    data class VideoBookmark(
        val id: String,
        val timeMs: Long,
        val note: String
    )

    fun getBookmarks(uriKey: String): List<VideoBookmark> {
        val root = loadBookmarksRoot()
        val arr = root.optJSONArray(uriKey) ?: return emptyList()
        val result = mutableListOf<VideoBookmark>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            result.add(
                VideoBookmark(
                    id = o.optString("id"),
                    timeMs = o.optLong("t", 0L),
                    note = o.optString("n", "")
                )
            )
        }
        return result.sortedBy { it.timeMs }
    }

    fun addBookmark(uriKey: String, timeMs: Long, note: String) {
        val list = getBookmarks(uriKey).toMutableList()
        list.add(VideoBookmark(UUID.randomUUID().toString(), timeMs, note.trim()))
        persistBookmarks(uriKey, list.sortedBy { it.timeMs })
    }

    fun removeBookmark(uriKey: String, bookmarkId: String) {
        val list = getBookmarks(uriKey).filterNot { it.id == bookmarkId }
        persistBookmarks(uriKey, list)
    }

    private fun loadBookmarksRoot(): JSONObject {
        val raw = prefs.getString(KEY_BOOKMARKS, null) ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    private fun persistBookmarks(uriKey: String, list: List<VideoBookmark>) {
        val root = loadBookmarksRoot()
        if (list.isEmpty()) {
            root.remove(uriKey)
        } else {
            val arr = JSONArray()
            for (b in list) {
                arr.put(
                    JSONObject().apply {
                        put("id", b.id)
                        put("t", b.timeMs)
                        put("n", b.note)
                    }
                )
            }
            root.put(uriKey, arr)
        }
        prefs.edit().putString(KEY_BOOKMARKS, root.toString()).apply()
    }

    // --- Gallery Imported Videos ---

    fun getGalleryVideos(): List<LocalVideo> {
        val raw = prefs.getString(KEY_GALLERY_VIDEOS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val result = mutableListOf<LocalVideo>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val uriStr = o.optString("uri")
                if (uriStr.isBlank()) continue
                result.add(
                    LocalVideo(
                        id = o.optLong("id", uriStr.hashCode().toLong()),
                        uri = Uri.parse(uriStr),
                        title = o.optString("title", "Видео"),
                        displayName = o.optString("name", "video.mp4"),
                        folderName = "Из галереи",
                        durationMs = o.optLong("dur", 0L),
                        sizeBytes = o.optLong("size", 0L),
                        dateAdded = o.optLong("date", System.currentTimeMillis() / 1000L),
                        width = o.optInt("w", 0),
                        height = o.optInt("h", 0),
                        extension = o.optString("ext", "VID")
                    )
                )
            }
            result
        }.getOrDefault(emptyList())
    }

    fun addGalleryVideos(newVideos: List<LocalVideo>) {
        if (newVideos.isEmpty()) return
        val current = getGalleryVideos().toMutableList()
        for (vid in newVideos) {
            current.removeAll { it.uri.toString() == vid.uri.toString() }
            current.add(0, vid.copy(folderName = "Из галереи"))
        }
        persistGalleryVideos(current)
    }

    fun removeGalleryVideo(uriString: String) {
        val current = getGalleryVideos().toMutableList()
        current.removeAll { it.uri.toString() == uriString }
        persistGalleryVideos(current)
    }

    private fun persistGalleryVideos(list: List<LocalVideo>) {
        val arr = JSONArray()
        for (v in list) {
            arr.put(
                JSONObject().apply {
                    put("id", v.id)
                    put("uri", v.uri.toString())
                    put("title", v.title)
                    put("name", v.displayName)
                    put("dur", v.durationMs)
                    put("size", v.sizeBytes)
                    put("date", v.dateAdded)
                    put("w", v.width)
                    put("h", v.height)
                    put("ext", v.extension)
                }
            )
        }
        prefs.edit().putString(KEY_GALLERY_VIDEOS, arr.toString()).apply()
    }

    /**
     * Resets all player settings to factory defaults while preserving bookmarks, gallery imports & history.
     */
    fun resetAllSettings() {
        val savedPositions = prefs.getString(KEY_POSITIONS, null)
        val savedStreams = prefs.getString(KEY_STREAMS, null)
        val savedHistory = prefs.getString(KEY_HISTORY, null)
        val savedGallery = prefs.getString(KEY_GALLERY_VIDEOS, null)
        val savedBookmarks = prefs.getString(KEY_BOOKMARKS, null)
        prefs.edit().clear().apply()
        prefs.edit().apply {
            if (savedPositions != null) putString(KEY_POSITIONS, savedPositions)
            if (savedStreams != null) putString(KEY_STREAMS, savedStreams)
            if (savedHistory != null) putString(KEY_HISTORY, savedHistory)
            if (savedGallery != null) putString(KEY_GALLERY_VIDEOS, savedGallery)
            if (savedBookmarks != null) putString(KEY_BOOKMARKS, savedBookmarks)
        }.apply()
    }
}
