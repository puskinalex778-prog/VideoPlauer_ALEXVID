package com.sanxvid.player.player

import android.Manifest
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.util.Rational
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.sanxvid.player.R
import com.sanxvid.player.data.CacheHelper
import com.sanxvid.player.data.PlayerPreferences
import com.sanxvid.player.data.VideoScanner
import com.sanxvid.player.databinding.ActivityPlayerBinding
import com.sanxvid.player.databinding.DialogBookmarksBinding
import com.sanxvid.player.databinding.DialogEqualizerBinding
import com.sanxvid.player.databinding.DialogSubtitlesBinding
import com.sanxvid.player.databinding.DialogVideoFilterBinding
import com.sanxvid.player.model.FormatUtils
import com.sanxvid.player.model.HistoryItem
import com.sanxvid.player.ui.SettingsActivity
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_USER_AGENT = "extra_user_agent"
        const val EXTRA_REFERER = "extra_referer"
        const val EXTRA_CACHE_MS = "extra_cache_ms"
        const val EXTRA_USE_PLAYLIST_HOLDER = "extra_use_playlist_holder"
        const val EXTRA_PLAYLIST_INDEX = "extra_playlist_index"

        fun createIntent(
            context: Context,
            uriString: String,
            title: String = "",
            userAgent: String = "",
            referer: String = "",
            cacheMs: Int = -1,
            playlistUris: ArrayList<String>? = null,
            playlistTitles: ArrayList<String>? = null,
            playlistIndex: Int = 0
        ): Intent {
            val hasPlaylist = !playlistUris.isNullOrEmpty()
            if (hasPlaylist) {
                PlaylistHolder.set(
                    uris = playlistUris!!,
                    titles = playlistTitles ?: emptyList(),
                    startIndex = playlistIndex
                )
            } else {
                PlaylistHolder.clear()
            }
            return Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_URI, uriString)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_USER_AGENT, userAgent)
                putExtra(EXTRA_REFERER, referer)
                putExtra(EXTRA_CACHE_MS, cacheMs)
                putExtra(EXTRA_USE_PLAYLIST_HOLDER, hasPlaylist)
                putExtra(EXTRA_PLAYLIST_INDEX, playlistIndex)
            }
        }
    }

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var prefs: PlayerPreferences
    private lateinit var audioManager: AudioManager
    private lateinit var normalGestureHelper: PlayerGestureHelper
    private lateinit var zoomPanHelper: ZoomPanGestureHelper

    private var libVLC: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var activePfd: ParcelFileDescriptor? = null

    private var currentUriString: String = ""
    private var currentTitle: String = ""
    private var currentUserAgent: String = ""
    private var currentReferer: String = ""
    private var currentCacheMs: Int = 2000
    private var isOnlineStream: Boolean = false

    private var playlistUris: List<String> = emptyList()
    private var playlistTitles: List<String> = emptyList()
    private var playlistIndex: Int = 0

    private var isControlsVisible = true
    private var isLocked = false
    private var isRepeatEnabled = false
    private var isSeekingFromBar = false
    private var pendingResumePosition = 0L
    private var hasAppliedResume = false
    private var normalPlaybackRate = 1.0f
    private var softwareVolumeBoost = 100 // 100..200

    // Film Review: Zoom & Pan + Frame-by-Frame + Screenshot state
    private var isZoomMode = false
    private var isReviewModeActive = false
    private var isReviewBarVisible = true
    private var preciseFrameTimeMs: Double = -1.0
    private var pendingScreenshotCrop: Boolean = true
    private var frameRepeatRunnable: Runnable? = null
    private var lastPreviewBitmap: Bitmap? = null
    private var lastScreenshotUri: Uri? = null
    private val reviewSlowMoSteps = floatArrayOf(1.0f, 0.5f, 0.25f, 0.1f)
    private var reviewSlowMoIndex = 0
    private var darkBoostBeforeReview = VideoColorConfig.STANDARD
    private var isReviewDarkBoostOn = false

    // PRO Features: Color Filter, A-B Loop, Equalizer, Clock/Battery
    private var colorConfig = VideoColorConfig.STANDARD
    private var abLoopStartMs: Long = -1L
    private var abLoopEndMs: Long = -1L
    private var activeEqualizer: MediaPlayer.Equalizer? = null
    private val clockUpdateRunnable = object : Runnable {
        override fun run() {
            updateClockAndBattery()
            handler.postDelayed(this, 15_000L)
        }
    }

    // Android TV / Remote D-Pad progressive seek state
    private var isTvMode = false
    private var lastAppliedUiScale = 1.0f
    private var remoteSeekActive = false
    private var remoteSeekHoldStartTimeMs = 0L
    private var remoteSeekBasePosMs = 0L
    private var remoteSeekTargetMs = 0L
    private var remoteSeekDirection = 0 // -1 left, +1 right
    private val remoteSeekCommitRunnable = Runnable { commitRemoteSeek() }

    // TV Screensaver idle timer state
    private var isScreensaverActive = false
    private val screensaverRunnable = Runnable { showTvScreensaver() }

    // Audio Focus & Headphone unplug safety
    private var audioFocusRequest: AudioFocusRequest? = null
    private var noisyReceiverRegistered = false
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (mediaPlayer?.isPlaying == true) {
                    mediaPlayer?.pause()
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                mediaPlayer?.setVolume((softwareVolumeBoost * 0.35f).roundToInt().coerceAtLeast(15))
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                mediaPlayer?.setVolume(softwareVolumeBoost)
            }
        }
    }
    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                if (mediaPlayer?.isPlaying == true) {
                    mediaPlayer?.pause()
                }
            }
        }
    }

    private val scaleModes = listOf(
        MediaPlayer.ScaleType.SURFACE_BEST_FIT to R.string.scale_best_fit,
        MediaPlayer.ScaleType.SURFACE_FIT_SCREEN to R.string.scale_fit_screen,
        MediaPlayer.ScaleType.SURFACE_FILL to R.string.scale_fill,
        MediaPlayer.ScaleType.SURFACE_16_9 to R.string.scale_16_9,
        MediaPlayer.ScaleType.SURFACE_4_3 to R.string.scale_4_3,
        MediaPlayer.ScaleType.SURFACE_ORIGINAL to R.string.scale_original
    )
    private var currentScaleIndex = 0

    private val handler = Handler(Looper.getMainLooper())
    private val hideControlsRunnable = Runnable { setControlsVisible(false) }
    private val hideOsdRunnable = Runnable { binding.layoutOsd.visibility = View.GONE }
    private val hideScreenshotPreviewRunnable = Runnable {
        binding.cardScreenshotPreview.visibility = View.GONE
    }
    private val hideDoubleTapRunnable = Runnable {
        binding.tvDoubleTapLeft.visibility = View.GONE
        binding.tvDoubleTapRight.visibility = View.GONE
    }
    private val hideUnlockBtnRunnable = Runnable {
        if (isLocked) binding.btnUnlock.visibility = View.GONE
    }
    private var sleepTimerRunnable: Runnable? = null

    private val pickSubtitleLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            loadExternalSubtitle(uri)
        }
    }

    private val writePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            performScreenshot(pendingScreenshotCrop)
        } else {
            Toast.makeText(this, R.string.screenshot_permission_needed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PlayerPreferences(this)
        isTvMode = prefs.isTvModeEffective(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        currentScaleIndex = prefs.defaultAspectIndex
        binding.playerRoot.keepScreenOn = prefs.keepScreenOn

        applyOrientationPreference()
        setupImmersiveSystemUi()
        try {
            initVlcEngine()
        } catch (t: Throwable) {
            showPlaybackError("Ошибка движка плеера: ${t.localizedMessage ?: t.javaClass.simpleName}")
        }
        setupControls()
        setupGestures()
        setupReviewControls()
        applyTvUiMode()
        binding.camripOverlayView.setCamripEnabled(prefs.camripModeEnabled)
        applyAudioVisualizerMode()
        registerNoisyReceiver()
        try {
            handleIntent(intent)
        } catch (t: Throwable) {
            showPlaybackError("Ошибка открытия видео: ${t.localizedMessage ?: t.javaClass.simpleName}")
        }
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        runCatching {
            registerReceiver(becomingNoisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            noisyReceiverRegistered = true
        }
    }

    private fun requestPlayerAudioFocus() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener(audioFocusListener)
                    .build()
                audioFocusRequest = req
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    audioFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN
                )
            }
        }
    }

    private fun abandonPlayerAudioFocus() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(audioFocusListener)
            }
        }
    }

    private fun applyAudioVisualizerMode() {
        val style = when (prefs.audioVisualizerMode) {
            1 -> AudioVisualizerView.Style.NEON_SPECTRUM
            2 -> AudioVisualizerView.Style.COSMIC_WARP
            else -> AudioVisualizerView.Style.OFF
        }
        binding.audioVisualizerView.setVisualizerStyle(style)
        binding.audioVisualizerView.setPlaying(mediaPlayer?.isPlaying == true)
    }

    override fun onResume() {
        super.onResume()
        setupImmersiveSystemUi()
        val newTvMode = prefs.isTvModeEffective(this)
        val newUiScale = prefs.getEffectiveUiScale(this)
        if (newTvMode != isTvMode || newUiScale != lastAppliedUiScale) {
            isTvMode = newTvMode
            applyTvUiMode()
        }
        binding.camripOverlayView.setCamripEnabled(prefs.camripModeEnabled)
        binding.camripOverlayView.setVideoPlaying(mediaPlayer?.isPlaying == true)
        applyAudioVisualizerMode()
        binding.playerRoot.keepScreenOn = prefs.keepScreenOn
        runCatching { mediaPlayer?.setAudioDelay(prefs.defaultAudioDelayMs * 1000L) }
        updateClockAndBattery()
        handler.removeCallbacks(clockUpdateRunnable)
        handler.postDelayed(clockUpdateRunnable, 15_000L)
        if (mediaPlayer?.isPlaying != true) {
            scheduleTvScreensaver()
        }
    }

    private fun scheduleTvScreensaver() {
        handler.removeCallbacks(screensaverRunnable)
        if (!isTvMode || isScreensaverActive) return
        val mins = prefs.screensaverTimeoutMinutes
        if (mins <= 0) return
        // Only trigger screensaver when video is paused / stopped / error (never during playback)
        if (mediaPlayer?.isPlaying == true) return
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (inPip) return
        handler.postDelayed(screensaverRunnable, mins * 60_000L)
    }

    private fun cancelTvScreensaverTimer() {
        handler.removeCallbacks(screensaverRunnable)
    }

    private fun showTvScreensaver() {
        if (!isTvMode || isFinishing || isDestroyed) return
        if (mediaPlayer?.isPlaying == true) return
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (inPip) return
        isScreensaverActive = true
        val modeIdx = prefs.pickNextScreensaverIndex()
        val mode = when (modeIdx) {
            0 -> TvScreensaverView.Mode.FISH
            1 -> TvScreensaverView.Mode.BROKEN_ROACH
            2 -> TvScreensaverView.Mode.CINEMA
            3 -> TvScreensaverView.Mode.MATRIX
            else -> TvScreensaverView.Mode.COSMOS_NEON
        }
        // Hide HUD controls so the real paused video frame shows cleanly behind transparent cracks or inside cinema!
        setControlsVisible(false)
        val snapshot = if (mode == TvScreensaverView.Mode.CINEMA) {
            runCatching {
                ScreenshotHelper.findTextureView(binding.vlcVideoLayout)?.bitmap
            }.getOrNull()
        } else {
            null
        }
        binding.tvScreensaverView.start(mode, snapshot)
    }

    private fun dismissTvScreensaver() {
        if (!isScreensaverActive) return
        isScreensaverActive = false
        binding.tvScreensaverView.stop()
        scheduleTvScreensaver()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (isScreensaverActive) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                dismissTvScreensaver()
            }
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            scheduleTvScreensaver()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun applyTvUiMode() {
        val density = resources.displayMetrics.density
        val uiScale = prefs.getEffectiveUiScale(this)
        lastAppliedUiScale = uiScale
        fun sdp(baseDp: Int): Int = (baseDp * uiScale * density).roundToInt()

        binding.gestureOverlay.isFocusable = false
        binding.vlcVideoLayout.isFocusable = false

        val topButtons = listOf(
            binding.btnBack,
            binding.btnPip,
            binding.btnRotate,
            binding.btnProTools,
            binding.btnPlayerSettings
        )
        val bottomButtons = listOf(
            binding.btnLock,
            binding.btnScreenshot,
            binding.btnZoomMode,
            binding.btnFrameMode,
            binding.btnBookmarks,
            binding.btnEqualizer,
            binding.btnVideoFilter,
            binding.btnSubtitles,
            binding.btnAudioTrack,
            binding.btnRepeat,
            binding.btnAspectRatio
        )
        val centerPillButtons = listOf(
            binding.btnRewind,
            binding.btnPlayPause,
            binding.btnForward,
            binding.btnUnlock
        )

        val topSize = sdp(40)
        val topPad = sdp(8)
        for (btn in topButtons) {
            btn.isFocusable = true
            btn.setBackgroundResource(R.drawable.bg_tv_focus_selector)
            btn.setPadding(topPad, topPad, topPad, topPad)
            btn.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            btn.layoutParams = btn.layoutParams.apply {
                width = topSize
                height = topSize
            }
        }

        binding.btnSpeed.isFocusable = true
        binding.btnSpeed.setBackgroundResource(R.drawable.bg_tv_osd_selector)
        binding.btnSpeed.textSize = 13f * uiScale
        binding.btnSpeed.layoutParams = binding.btnSpeed.layoutParams.apply {
            height = sdp(36)
        }
        binding.tvVideoTitle.textSize = 16f * uiScale
        binding.tvClockBattery.textSize = 11f * uiScale

        val playSize = sdp(68)
        val playPad = sdp(16)
        val skipSize = sdp(52)
        val skipPad = sdp(12)
        val prevNextSize = sdp(46)

        for (btn in centerPillButtons) {
            btn.isFocusable = true
            btn.setBackgroundResource(R.drawable.bg_tv_osd_selector)
        }
        binding.btnPlayPause.setPadding(playPad, playPad, playPad, playPad)
        binding.btnPlayPause.layoutParams = binding.btnPlayPause.layoutParams.apply {
            width = playSize
            height = playSize
        }
        for (btn in listOf(binding.btnRewind, binding.btnForward)) {
            btn.setPadding(skipPad, skipPad, skipPad, skipPad)
            btn.layoutParams = btn.layoutParams.apply {
                width = skipSize
                height = skipSize
            }
        }
        for (btn in listOf(binding.btnPrevVideo, binding.btnNextVideo)) {
            btn.isFocusable = true
            btn.setBackgroundResource(R.drawable.bg_tv_focus_selector)
            btn.setPadding(topPad, topPad, topPad, topPad)
            btn.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            btn.layoutParams = btn.layoutParams.apply {
                width = prevNextSize
                height = prevNextSize
            }
        }

        val bottomSize = sdp(42)
        val bottomPad = sdp(8)
        for (btn in bottomButtons) {
            btn.isFocusable = true
            btn.setBackgroundResource(R.drawable.bg_tv_focus_selector)
            btn.setPadding(bottomPad, bottomPad, bottomPad, bottomPad)
            btn.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            btn.layoutParams = btn.layoutParams.apply {
                width = bottomSize
                height = bottomSize
            }
        }

        binding.seekBar.isFocusable = true
        binding.tvCurrentTime.textSize = 12f * uiScale
        binding.tvTotalTime.textSize = 12f * uiScale
        binding.btnErrorRetry.isFocusable = true
        binding.btnErrorClose.isFocusable = true
    }

    private fun updateClockAndBattery() {
        if (!prefs.showClockBattery) {
            binding.tvClockBattery.visibility = View.GONE
            return
        }
        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        binding.tvClockBattery.text = if (pct in 0..100) "$timeStr • 🔋 $pct%" else timeStr
        binding.tvClockBattery.visibility = View.VISIBLE
    }

    private fun applyOrientationPreference() {
        requestedOrientation = when (prefs.orientationMode) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            3 -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        saveCurrentProgress()
        exitReviewAndZoomMode(showNormalControls = false)
        handleIntent(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::zoomPanHelper.isInitialized && isZoomMode) {
            binding.vlcVideoLayout.post {
                zoomPanHelper.reset()
            }
        }
    }

    private fun setupImmersiveSystemUi() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun initVlcEngine() {
        val aout = if (prefs.audioOutputMode == 1) "--aout=opensles" else "--aout=android_audiotrack"
        val options = arrayListOf(
            aout,
            if (prefs.audioTimeStretch) "--audio-time-stretch" else "--no-audio-time-stretch",
            "--freetype-rel-fontsize=${prefs.subtitleRelFontSize}",
            "--freetype-color=${prefs.subtitleColor}",
            "--freetype-outline-thickness=4",
            "--freetype-background-opacity=${prefs.subtitleBgOpacity}",
            "--avcodec-fast"
        )
        // HDMI Digital Passthrough vs Software Audio DSP Processors
        if (prefs.audioPassthrough && prefs.audioOutputMode == 0) {
            options.add("--spdif")
        } else {
            when (prefs.audioDspMode) {
                1 -> {
                    // Night Mode Dynamic Range Compressor (boosts quiet dialogue, tames explosions)
                    options.add("--audio-filter=compressor")
                    options.add("--compressor-rms-peak=0.2")
                    options.add("--compressor-attack=30.0")
                    options.add("--compressor-release=250.0")
                    options.add("--compressor-threshold=-20.0")
                    options.add("--compressor-ratio=4.0")
                    options.add("--compressor-knee=2.5")
                    options.add("--compressor-makeup-gain=10.0")
                }

                2 -> {
                    // Voice / Dialogue Clarity Boost (gentle compression + vocal presence EQ)
                    options.add("--audio-filter=compressor")
                    options.add("--compressor-rms-peak=0.1")
                    options.add("--compressor-attack=25.0")
                    options.add("--compressor-release=200.0")
                    options.add("--compressor-threshold=-18.0")
                    options.add("--compressor-ratio=3.5")
                    options.add("--compressor-makeup-gain=9.0")
                }

                3 -> {
                    // Volume Normalizer (evens out loudness across tracks & scenes)
                    options.add("--audio-filter=normvol")
                    options.add("--norm-buff-size=20")
                    options.add("--norm-max-level=2.0")
                }

                4 -> {
                    // 3D Spatializer (wider cinema soundstage on TV / headphones)
                    options.add("--audio-filter=spatializer")
                    options.add("--spatializer-roomsize=0.6")
                    options.add("--spatializer-width=1.0")
                    options.add("--spatializer-wet=0.25")
                    options.add("--spatializer-dry=0.65")
                    options.add("--spatializer-damp=0.5")
                }
            }
        }
        if (prefs.subtitleAutoLoad) {
            options.add("--sub-autodetect-file")
        }
        if (prefs.subtitleEncoding.isNotBlank()) {
            options.add("--subsdec-encoding=${prefs.subtitleEncoding}")
        }
        if (prefs.httpReconnect) {
            options.add("--http-reconnect")
        }
        when (prefs.deinterlaceMode) {
            0 -> options.add("--deinterlace=-1")
            1 -> options.add("--deinterlace=0")
            2 -> options.add("--deinterlace=1")
        }
        libVLC = LibVLC(this, options)
        mediaPlayer = MediaPlayer(libVLC).apply {
            // useTextureView = true enables smooth 1x-12x zoom/pan & clean direct video screenshots
            attachViews(binding.vlcVideoLayout, null, true, true)
            videoScale = scaleModes[currentScaleIndex].first
            setEventListener { event -> handleVlcEvent(event) }
        }
    }

    /**
     * Rebuilds LibVLC with updated audio DSP/output settings and seamlessly resumes at the exact timestamp.
     */
    private fun reloadAudioEngineAtCurrentPosition() {
        val resumePos = mediaPlayer?.time?.coerceAtLeast(0L) ?: 0L
        val uriToPlay = currentUriString
        val titleToPlay = currentTitle
        if (uriToPlay.isBlank()) return

        runCatching {
            mediaPlayer?.apply {
                stop()
                detachViews()
                release()
            }
            mediaPlayer = null
            libVLC?.release()
            libVLC = null
        }

        try {
            initVlcEngine()
            prefs.savePosition(uriToPlay, resumePos, mediaPlayer?.length ?: 0L)
            playMedia(uriToPlay, titleToPlay)
            pendingResumePosition = resumePos
            hasAppliedResume = false
        } catch (t: Throwable) {
            showPlaybackError("Ошибка перезапуска аудиодвижка: ${t.localizedMessage}")
        }
    }

    private fun handleIntent(intent: Intent) {
        val useHolder = intent.getBooleanExtra(EXTRA_USE_PLAYLIST_HOLDER, false)
        var uriString = intent.getStringExtra(EXTRA_URI).orEmpty()
        var title = intent.getStringExtra(EXTRA_TITLE).orEmpty()

        if (useHolder && PlaylistHolder.uris.isNotEmpty()) {
            val idx = intent.getIntExtra(EXTRA_PLAYLIST_INDEX, PlaylistHolder.startIndex)
                .coerceIn(0, PlaylistHolder.uris.lastIndex)
            if (uriString.isBlank() || PlaylistHolder.uris[idx] == uriString) {
                playlistUris = PlaylistHolder.uris
                playlistTitles = PlaylistHolder.titles
                playlistIndex = idx
            } else {
                playlistUris = emptyList()
                playlistTitles = emptyList()
                playlistIndex = 0
            }
        } else {
            playlistUris = emptyList()
            playlistTitles = emptyList()
            playlistIndex = 0
        }

        currentUserAgent = intent.getStringExtra(EXTRA_USER_AGENT).orEmpty()
        currentReferer = intent.getStringExtra(EXTRA_REFERER).orEmpty()
        val extraCache = intent.getIntExtra(EXTRA_CACHE_MS, -1)
        currentCacheMs = if (extraCache > 0) extraCache else prefs.networkCachingMs

        if (uriString.isBlank()) {
            when (intent.action) {
                Intent.ACTION_VIEW -> {
                    val dataUri = intent.data
                    if (dataUri != null) {
                        uriString = dataUri.toString()
                        title = VideoScanner.resolveDisplayName(this, dataUri)
                    }
                }

                Intent.ACTION_SEND -> {
                    val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    if (streamUri != null) {
                        uriString = streamUri.toString()
                        title = VideoScanner.resolveDisplayName(this, streamUri)
                    } else {
                        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                        val extracted = FormatUtils.extractUrlFromText(sharedText)
                        if (!extracted.isNullOrBlank()) {
                            uriString = extracted
                            title = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                                ?.takeIf { it.isNotBlank() }
                                ?: VideoScanner.resolveDisplayName(this, Uri.parse(extracted))
                        }
                    }
                }
            }
        }

        if (uriString.isBlank()) {
            Toast.makeText(this, R.string.invalid_url, Toast.LENGTH_LONG).show()
            finish()
            return
        }

        if (title.isBlank()) {
            title = VideoScanner.resolveDisplayName(this, Uri.parse(uriString))
        }

        updatePlaylistButtons()
        playMedia(uriString, title)
    }

    private fun playMedia(uriString: String, title: String) {
        val player = mediaPlayer ?: return
        val vlc = libVLC ?: return

        currentUriString = uriString
        currentTitle = title
        isOnlineStream = FormatUtils.isNetworkUrl(uriString)
        hasAppliedResume = false
        pendingResumePosition = if (prefs.resumePlayback) prefs.getPosition(uriString) else 0L
        normalPlaybackRate = prefs.defaultSpeed
        softwareVolumeBoost = 100
        preciseFrameTimeMs = -1.0

        binding.tvVideoTitle.text = title
        binding.tvStreamBadge.visibility = if (isOnlineStream) View.VISIBLE else View.GONE
        binding.btnSpeed.text = "${normalPlaybackRate}x"
        binding.layoutError.visibility = View.GONE
        binding.layoutBuffering.visibility = View.VISIBLE
        binding.tvBuffering.text = getString(R.string.loading_video)
        binding.seekBar.progress = 0
        binding.tvCurrentTime.text = "00:00"
        binding.tvTotalTime.text = "00:00"

        runCatching { player.stop() }
        closeActivePfd()

        val uri = Uri.parse(uriString)
        var resolvedLocalPath: String? = null
        val media: Media = try {
            if (uri.scheme == "content") {
                val localPath = VideoScanner.resolveReadableFilePath(this, uri)
                if (!localPath.isNullOrBlank()) {
                    resolvedLocalPath = localPath
                    Media(vlc, localPath)
                } else {
                    val pfd = contentResolver.openFileDescriptor(uri, "r")
                        ?: throw IllegalStateException("Cannot open content descriptor")
                    activePfd = pfd
                    Media(vlc, pfd.fileDescriptor)
                }
            } else {
                Media(vlc, uri)
            }
        } catch (se: SecurityException) {
            showPlaybackError("Доступ к файлу истёк — выберите его снова из Галереи")
            return
        } catch (t: Throwable) {
            showPlaybackError(t.localizedMessage ?: t.javaClass.simpleName)
            return
        }

        try {
            when (prefs.hwDecodingMode) {
                0 -> media.setHWDecoderEnabled(true, false)
                1 -> media.setHWDecoderEnabled(true, true)
                2 -> media.setHWDecoderEnabled(false, false)
            }

            media.addOption(":network-caching=$currentCacheMs")
            media.addOption(":file-caching=500")
            media.addOption(":live-caching=$currentCacheMs")
            val effectiveUa = currentUserAgent.ifBlank { prefs.defaultUserAgent }
            if (effectiveUa.isNotBlank()) {
                media.addOption(":http-user-agent=$effectiveUa")
            }
            if (currentReferer.isNotBlank()) {
                media.addOption(":http-referrer=$currentReferer")
            }

            player.media = media
            media.release()
            player.rate = normalPlaybackRate
            player.setVolume(softwareVolumeBoost)
            runCatching { player.setAudioDelay(prefs.defaultAudioDelayMs * 1000L) }
            runCatching { applySavedEqualizer() }
            clearAbLoop()
            player.play()
        } catch (t: Throwable) {
            runCatching { media.release() }
            showPlaybackError(t.localizedMessage ?: t.javaClass.simpleName)
            return
        }

        if (!isOnlineStream && prefs.subtitleAutoLoad) {
            val subSearchUri = resolvedLocalPath?.let { Uri.fromFile(File(it)) } ?: uri
            val companionSubs = SubtitleHelper.findCompanionSubtitles(subSearchUri)
            companionSubs.firstOrNull()?.let { subUri ->
                runCatching { player.addSlave(IMedia.Slave.Type.Subtitle, subUri, true) }
            }
        }

        prefs.addToHistory(
            HistoryItem(
                uriString = uriString,
                title = title,
                isOnline = isOnlineStream,
                positionMs = pendingResumePosition,
                durationMs = 0L,
                timestamp = System.currentTimeMillis(),
                userAgent = currentUserAgent,
                referer = currentReferer
            )
        )

        if (!isReviewModeActive) {
            setControlsVisible(true)
        }
    }

    private fun handleVlcEvent(event: MediaPlayer.Event) {
        val player = mediaPlayer ?: return
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            when (event.type) {
                MediaPlayer.Event.Opening -> {
                    binding.layoutError.visibility = View.GONE
                    binding.layoutBuffering.visibility = View.VISIBLE
                    binding.tvBuffering.text = getString(R.string.loading_video)
                }

                MediaPlayer.Event.Buffering -> {
                    val pct = event.buffering.roundToInt().coerceIn(0, 100)
                    if (pct >= 100) {
                        binding.layoutBuffering.visibility = View.GONE
                    } else {
                        binding.layoutBuffering.visibility = View.VISIBLE
                        binding.tvBuffering.text = "${getString(R.string.buffering)} $pct%"
                    }
                }

                MediaPlayer.Event.Playing -> {
                    requestPlayerAudioFocus()
                    cancelTvScreensaverTimer()
                    if (isScreensaverActive) dismissTvScreensaver()
                    binding.camripOverlayView.setVideoPlaying(true)
                    binding.audioVisualizerView.setPlaying(true)
                    binding.layoutBuffering.visibility = View.GONE
                    binding.layoutError.visibility = View.GONE
                    preciseFrameTimeMs = -1.0
                    binding.btnPlayPause.setImageResource(R.drawable.ic_pause)
                    binding.btnReviewPlayPause.setImageResource(R.drawable.ic_pause)
                    if (!hasAppliedResume && pendingResumePosition > 3000L && player.length > pendingResumePosition + 5000L) {
                        hasAppliedResume = true
                        player.setTime(pendingResumePosition)
                    }
                    scheduleHideControls()
                }

                MediaPlayer.Event.Paused -> {
                    binding.camripOverlayView.setVideoPlaying(false)
                    binding.audioVisualizerView.setPlaying(false)
                    binding.btnPlayPause.setImageResource(R.drawable.ic_play)
                    binding.btnReviewPlayPause.setImageResource(R.drawable.ic_play)
                    handler.removeCallbacks(hideControlsRunnable)
                    updateReviewTimecode(if (preciseFrameTimeMs >= 0.0) preciseFrameTimeMs.roundToLong() else player.time)
                    scheduleTvScreensaver()
                }

                MediaPlayer.Event.LengthChanged -> {
                    val len = event.lengthChanged
                    if (len > 0L) {
                        binding.tvTotalTime.text = FormatUtils.formatDuration(len)
                        if (!hasAppliedResume && pendingResumePosition > 3000L && len > pendingResumePosition + 5000L) {
                            hasAppliedResume = true
                            player.setTime(pendingResumePosition)
                        }
                    }
                }

                MediaPlayer.Event.TimeChanged -> {
                    val time = event.timeChanged
                    val len = player.length
                    // A-B Loop auto jump back to point A
                    if (abLoopStartMs >= 0L && abLoopEndMs > abLoopStartMs && time >= abLoopEndMs) {
                        player.setTime(abLoopStartMs, false)
                        return@runOnUiThread
                    }
                    if (!isSeekingFromBar && !remoteSeekActive) {
                        binding.tvCurrentTime.text = FormatUtils.formatDuration(time)
                        if (len > 0L) {
                            binding.tvTotalTime.text = FormatUtils.formatDuration(len)
                            val progress = ((time.toDouble() / len.toDouble()) * 1000.0).roundToInt()
                                .coerceIn(0, 1000)
                            binding.seekBar.progress = progress
                        }
                    }
                    if (isReviewModeActive && player.isPlaying) {
                        updateReviewTimecode(time)
                    }
                }

                MediaPlayer.Event.EndReached -> {
                    prefs.savePosition(currentUriString, 0L, player.length)
                    when {
                        isRepeatEnabled -> playMedia(currentUriString, currentTitle)
                        prefs.autoPlayNext && playlistUris.isNotEmpty() && playlistIndex + 1 < playlistUris.size -> {
                            playlistIndex++
                            updatePlaylistButtons()
                            playMedia(
                                playlistUris[playlistIndex],
                                playlistTitles.getOrElse(playlistIndex) { "" }
                            )
                        }

                        else -> {
                            binding.btnPlayPause.setImageResource(R.drawable.ic_play)
                            binding.btnReviewPlayPause.setImageResource(R.drawable.ic_play)
                            if (!isReviewModeActive) setControlsVisible(true)
                        }
                    }
                }

                MediaPlayer.Event.EncounteredError -> {
                    binding.layoutBuffering.visibility = View.GONE
                    showPlaybackError(null)
                }
            }
        }
    }

    private fun showPlaybackError(detail: String?) {
        binding.layoutError.visibility = View.VISIBLE
        binding.tvErrorMessage.text = if (detail.isNullOrBlank()) {
            getString(R.string.error_playback)
        } else {
            "${getString(R.string.error_playback)}\n($detail)"
        }
    }

    private fun setupControls() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnPlayPause.setOnClickListener {
            togglePlayPause()
            scheduleHideControls()
        }

        binding.btnRewind.setOnClickListener {
            seekBy(-prefs.seekStepSeconds * 1000L)
            showDoubleTapFeedback(left = true)
            scheduleHideControls()
        }

        binding.btnForward.setOnClickListener {
            seekBy(prefs.seekStepSeconds * 1000L)
            showDoubleTapFeedback(left = false)
            scheduleHideControls()
        }

        binding.btnPrevVideo.setOnClickListener {
            if (playlistIndex > 0) {
                saveCurrentProgress()
                playlistIndex--
                updatePlaylistButtons()
                playMedia(playlistUris[playlistIndex], playlistTitles.getOrElse(playlistIndex) { "" })
            }
        }

        binding.btnNextVideo.setOnClickListener {
            if (playlistIndex + 1 < playlistUris.size) {
                saveCurrentProgress()
                playlistIndex++
                updatePlaylistButtons()
                playMedia(playlistUris[playlistIndex], playlistTitles.getOrElse(playlistIndex) { "" })
            }
        }

        binding.btnLock.setOnClickListener {
            isLocked = true
            setControlsVisible(false)
            binding.layoutReviewBar.visibility = View.GONE
            binding.zoomMinimap.visibility = View.GONE
            binding.btnUnlock.visibility = View.VISIBLE
            scheduleHideUnlockButton()
            showOsd(R.drawable.ic_lock, getString(R.string.screen_locked))
        }

        binding.btnUnlock.setOnClickListener {
            isLocked = false
            binding.btnUnlock.visibility = View.GONE
            if (isReviewModeActive) {
                updateReviewUiState()
            } else {
                setControlsVisible(true)
            }
            showOsd(R.drawable.ic_unlock, getString(R.string.screen_unlocked))
        }

        // Screenshot button on main HUD
        binding.btnScreenshot.setOnClickListener {
            requestScreenshot(cropToVisibleZoom = false)
        }

        // Enter Zoom & Pan Review Mode (disables normal swipe gestures!)
        binding.btnZoomMode.setOnClickListener {
            enterZoomMode()
        }

        // Enter Frame-by-Frame Review Mode
        binding.btnFrameMode.setOnClickListener {
            enterFrameMode()
        }

        binding.btnRotate.setOnClickListener {
            requestedOrientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            scheduleHideControls()
        }

        binding.btnPlayerSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnPip.visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) View.VISIBLE else View.GONE
        binding.btnPip.setOnClickListener { enterPipMode() }

        binding.btnSpeed.setOnClickListener { showSpeedDialog() }
        binding.btnProTools.setOnClickListener { showProToolsMenu() }
        binding.btnBookmarks.setOnClickListener { showBookmarksDialog() }
        binding.btnEqualizer.setOnClickListener { showEqualizerDialog() }
        binding.btnVideoFilter.setOnClickListener { showVideoFilterDialog() }
        binding.tvAbLoopBadge.setOnClickListener {
            clearAbLoop()
            showOsd(R.drawable.ic_ab_loop, "A–B повтор выключен")
        }
        binding.btnSubtitles.setOnClickListener { showSubtitlesDialog() }
        binding.btnAudioTrack.setOnClickListener { showAudioTracksDialog() }

        binding.btnRepeat.setOnClickListener {
            isRepeatEnabled = !isRepeatEnabled
            binding.btnRepeat.alpha = if (isRepeatEnabled) 1.0f else 0.45f
            showOsd(
                R.drawable.ic_repeat,
                getString(if (isRepeatEnabled) R.string.repeat_on else R.string.repeat_off)
            )
            scheduleHideControls()
        }
        binding.btnRepeat.alpha = 0.45f

        binding.btnAspectRatio.setOnClickListener {
            currentScaleIndex = (currentScaleIndex + 1) % scaleModes.size
            applyCurrentScaleMode()
            scheduleHideControls()
        }

        binding.btnErrorRetry.setOnClickListener {
            playMedia(currentUriString, currentTitle)
        }
        binding.btnErrorClose.setOnClickListener { finish() }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) {
                isSeekingFromBar = true
                handler.removeCallbacks(hideControlsRunnable)
            }

            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val len = mediaPlayer?.length ?: 0L
                    if (len > 0L) {
                        val target = (len * (progress / 1000.0)).toLong()
                        binding.tvCurrentTime.text = FormatUtils.formatDuration(target)
                    }
                }
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                isSeekingFromBar = false
                preciseFrameTimeMs = -1.0
                val len = mediaPlayer?.length ?: 0L
                if (len > 0L) {
                    val target = (len * (seekBar.progress / 1000.0)).toLong()
                    mediaPlayer?.setTime(target, false)
                }
                scheduleHideControls()
            }
        })
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupReviewControls() {
        binding.btnZoomIn.setOnClickListener {
            if (!isZoomMode) {
                isZoomMode = true
                updateReviewUiState()
            }
            zoomPanHelper.zoomBy(1.4f)
        }
        binding.btnZoomOut.setOnClickListener { zoomPanHelper.zoomBy(1f / 1.4f) }
        binding.btnZoomReset.setOnClickListener { zoomPanHelper.reset(animate = true) }

        // Quick zoom preset pills (1x, 2x, 4x, 8x)
        binding.btnPresetZoom1x.setOnClickListener { zoomPanHelper.zoomToScale(1.0f) }
        binding.btnPresetZoom2x.setOnClickListener { ensureZoomModeAndScale(2.0f) }
        binding.btnPresetZoom4x.setOnClickListener { ensureZoomModeAndScale(4.0f) }
        binding.btnPresetZoom8x.setOnClickListener { ensureZoomModeAndScale(8.0f) }

        // Quick slow-motion toggle inside Review Mode (1.0x -> 0.5x -> 0.25x -> 0.1x)
        binding.btnReviewSlowMo.setOnClickListener {
            reviewSlowMoIndex = (reviewSlowMoIndex + 1) % reviewSlowMoSteps.size
            val rate = reviewSlowMoSteps[reviewSlowMoIndex]
            normalPlaybackRate = rate
            mediaPlayer?.rate = rate
            binding.btnSpeed.text = "${rate}x"
            binding.btnReviewSlowMo.text = "Слоумо: ${rate}x"
            showOsd(R.drawable.ic_frame_mode, "Скорость ${rate}x")
        }

        // Quick shadow boost for dark movie scenes inside Review Mode
        binding.btnReviewDarkBoost.setOnClickListener {
            if (!isReviewDarkBoostOn) {
                darkBoostBeforeReview = colorConfig
                colorConfig = VideoColorConfig.DARK_SCENES_BOOST.copy(mirrored = colorConfig.mirrored)
                isReviewDarkBoostOn = true
                binding.btnReviewDarkBoost.setTextColor(ContextCompat.getColor(this, R.color.accent_cyan))
                showOsd(R.drawable.ic_tune, "Ярче тени: ВКЛ")
            } else {
                colorConfig = darkBoostBeforeReview.copy(mirrored = colorConfig.mirrored)
                isReviewDarkBoostOn = false
                binding.btnReviewDarkBoost.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                showOsd(R.drawable.ic_tune, "Ярче тени: ВЫКЛ")
            }
            applyVideoColorConfig()
        }

        // Quick bookmark right from Review Bar
        binding.btnReviewBookmark.setOnClickListener {
            showBookmarksDialog()
        }

        // Interactive Mini-Map drag-to-pan
        binding.zoomMinimap.onNavigateListener = { nx, ny ->
            zoomPanHelper.panToNormalizedCenter(nx, ny)
        }

        // Floating screenshot preview card buttons
        binding.btnScreenshotOpen.setOnClickListener {
            val uri = lastScreenshotUri ?: return@setOnClickListener
            handler.removeCallbacks(hideScreenshotPreviewRunnable)
            binding.cardScreenshotPreview.visibility = View.GONE
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "image/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(viewIntent) }.onFailure {
                Toast.makeText(this, "Откройте альбом SANXVID в Галерее", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnScreenshotShare.setOnClickListener {
            val uri = lastScreenshotUri ?: return@setOnClickListener
            handler.removeCallbacks(hideScreenshotPreviewRunnable)
            binding.cardScreenshotPreview.visibility = View.GONE
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                startActivity(Intent.createChooser(shareIntent, "Поделиться скриншотом"))
            }
        }

        binding.btnReviewToggleZoom.setOnClickListener {
            if (isZoomMode) {
                isZoomMode = false
                zoomPanHelper.reset(animate = true)
                updateReviewUiState()
                showOsd(R.drawable.ic_zoom_in, getString(R.string.zoom_mode_off))
            } else {
                isZoomMode = true
                updateReviewUiState()
                showOsd(R.drawable.ic_zoom_in, getString(R.string.zoom_mode_on))
            }
        }

        // Short tap = screenshot visible zoomed area (or full frame at 1x)
        binding.btnReviewScreenshot.setOnClickListener {
            requestScreenshot(cropToVisibleZoom = true)
        }
        // Long press = always screenshot full uncropped frame
        binding.btnReviewScreenshot.setOnLongClickListener {
            requestScreenshot(cropToVisibleZoom = false)
            true
        }

        binding.btnReviewClose.setOnClickListener {
            exitReviewAndZoomMode(showNormalControls = true)
        }

        binding.btnReviewPlayPause.setOnClickListener {
            togglePlayPause()
        }

        binding.btnStepMinus1s.setOnClickListener { stepByMillis(-1000L) }
        binding.btnStepPlus1s.setOnClickListener { stepByMillis(1000L) }
        binding.btnFramePrev5.setOnClickListener { stepByFrames(-5) }
        binding.btnFrameNext5.setOnClickListener { stepByFrames(5) }

        // Frame-by-frame buttons support both single tap and hold-to-scrub!
        attachFrameHoldListener(binding.btnFramePrev, deltaFrames = -1)
        attachFrameHoldListener(binding.btnFrameNext, deltaFrames = 1)
    }

    private fun ensureZoomModeAndScale(targetScale: Float) {
        if (!isZoomMode) {
            isZoomMode = true
            updateReviewUiState()
        }
        zoomPanHelper.zoomToScale(targetScale, animate = true)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachFrameHoldListener(view: View, deltaFrames: Int) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    stopFrameAutoRepeat()
                    stepByFrames(deltaFrames)
                    val repeat = object : Runnable {
                        override fun run() {
                            stepByFrames(deltaFrames)
                            handler.postDelayed(this, 140L)
                        }
                    }
                    frameRepeatRunnable = repeat
                    handler.postDelayed(repeat, 380L)
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    stopFrameAutoRepeat()
                    true
                }

                else -> false
            }
        }
    }

    private fun stopFrameAutoRepeat() {
        frameRepeatRunnable?.let { handler.removeCallbacks(it) }
        frameRepeatRunnable = null
    }

    private fun enterZoomMode() {
        isReviewModeActive = true
        isZoomMode = true
        isReviewBarVisible = true
        setControlsVisible(false)
        updateReviewUiState()
        updateReviewTimecode(mediaPlayer?.time ?: 0L)
        showOsd(R.drawable.ic_zoom_in, getString(R.string.zoom_mode_on))
    }

    private fun enterFrameMode() {
        val player = mediaPlayer
        if (player?.isPlaying == true) {
            player.pause()
        }
        isReviewModeActive = true
        isReviewBarVisible = true
        setControlsVisible(false)
        updateReviewUiState()
        updateReviewTimecode(player?.time ?: 0L)
        showOsd(R.drawable.ic_frame_mode, getString(R.string.frame_mode_on))
    }

    private fun exitReviewAndZoomMode(showNormalControls: Boolean) {
        stopFrameAutoRepeat()
        isZoomMode = false
        isReviewModeActive = false
        isReviewBarVisible = false
        preciseFrameTimeMs = -1.0
        if (::zoomPanHelper.isInitialized) {
            zoomPanHelper.reset(animate = false)
        }
        binding.layoutReviewBar.visibility = View.GONE
        binding.tvZoomStatusBadge.visibility = View.GONE
        binding.zoomMinimap.visibility = View.GONE
        if (showNormalControls) {
            setControlsVisible(true)
        }
    }

    private fun updateReviewUiState() {
        binding.layoutReviewBar.visibility =
            if (isReviewModeActive && isReviewBarVisible) View.VISIBLE else View.GONE
        binding.layoutZoomButtons.visibility = if (isZoomMode) View.VISIBLE else View.GONE
        binding.tvZoomStatusBadge.visibility =
            if (isZoomMode && isReviewBarVisible) View.VISIBLE else View.GONE

        val zoomTint = ContextCompat.getColor(
            this,
            if (isZoomMode) R.color.accent_cyan else R.color.text_secondary
        )
        binding.btnReviewToggleZoom.setColorFilter(zoomTint)

        val scale = if (::zoomPanHelper.isInitialized) zoomPanHelper.scale else 1.0f
        val scaleStr = String.format(Locale.US, "%.1fx", scale)
        binding.btnZoomReset.text = scaleStr
        binding.tvZoomStatusBadge.text = "🔍 ЗУМ $scaleStr • жесты плеера отключены"
        binding.zoomMinimap.visibility =
            if (isZoomMode && scale > 1.15f && !isLocked) View.VISIBLE else View.GONE

        binding.btnReviewSlowMo.text = "Слоумо: ${normalPlaybackRate}x"
        binding.btnReviewPlayPause.setImageResource(
            if (mediaPlayer?.isPlaying == true) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    private fun getVideoFps(): Double {
        val vt = mediaPlayer?.currentVideoTrack
        if (vt != null && vt.frameRateNum > 0 && vt.frameRateDen > 0) {
            val fps = vt.frameRateNum.toDouble() / vt.frameRateDen.toDouble()
            if (fps in 5.0..240.0) return fps
        }
        return 25.0
    }

    private fun stepByFrames(deltaFrames: Int) {
        val player = mediaPlayer ?: return
        val len = player.length
        if (len <= 0L) return

        if (player.isPlaying) {
            player.pause()
            preciseFrameTimeMs = player.time.toDouble()
        } else if (preciseFrameTimeMs < 0.0) {
            preciseFrameTimeMs = player.time.toDouble()
        }

        val fps = getVideoFps()
        val exactFrameMs = (1000.0 / fps).coerceIn(4.0, 200.0)
        preciseFrameTimeMs = (preciseFrameTimeMs + deltaFrames * exactFrameMs).coerceIn(0.0, len.toDouble())
        val targetMs = preciseFrameTimeMs.roundToLong()
        player.setTime(targetMs, false)

        updateReviewTimecode(targetMs)
        binding.tvCurrentTime.text = FormatUtils.formatDuration(targetMs)
        val progress = ((targetMs.toDouble() / len.toDouble()) * 1000.0)
            .roundToInt()
            .coerceIn(0, 1000)
        binding.seekBar.progress = progress
    }

    private fun stepByMillis(deltaMs: Long) {
        val player = mediaPlayer ?: return
        val len = player.length
        if (len <= 0L) return

        val base = if (!player.isPlaying && preciseFrameTimeMs >= 0.0) preciseFrameTimeMs.roundToLong() else player.time
        val target = (base + deltaMs).coerceIn(0L, len)
        preciseFrameTimeMs = if (!player.isPlaying) target.toDouble() else -1.0
        player.setTime(target, false)

        updateReviewTimecode(target)
        binding.tvCurrentTime.text = FormatUtils.formatDuration(target)
    }

    private fun updateReviewTimecode(timeMs: Long) {
        val safeMs = timeMs.coerceAtLeast(0L)
        val msPart = safeMs % 1000L
        val fps = getVideoFps()
        val frameNum = ((safeMs / 1000.0) * fps).roundToLong()
        val fpsLabel = if (abs(fps - fps.roundToInt()) < 0.05) {
            "${fps.roundToInt()} fps"
        } else {
            String.format(Locale.US, "%.2f fps", fps)
        }
        binding.tvReviewTimecode.text = String.format(
            Locale.US,
            "#%d • %s.%03d • %s",
            frameNum,
            FormatUtils.formatDuration(safeMs),
            msPart,
            fpsLabel
        )
    }

    // --- Screenshots ---

    private fun requestScreenshot(cropToVisibleZoom: Boolean) {
        pendingScreenshotCrop = cropToVisibleZoom
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                writePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }
        performScreenshot(cropToVisibleZoom)
    }

    private fun performScreenshot(cropToVisibleZoom: Boolean) {
        val scale = if (::zoomPanHelper.isInitialized) zoomPanHelper.scale else 1.0f
        val tx = if (::zoomPanHelper.isInitialized) zoomPanHelper.translationX else 0f
        val ty = if (::zoomPanHelper.isInitialized) zoomPanHelper.translationY else 0f
        val vt = mediaPlayer?.currentVideoTrack

        val (bitmap, cropped) = ScreenshotHelper.captureVideoBitmap(
            viewportView = binding.videoViewport,
            vlcLayout = binding.vlcVideoLayout,
            scale = scale,
            translationX = tx,
            translationY = ty,
            cropToVisibleViewport = cropToVisibleZoom,
            colorConfig = colorConfig,
            nativeVideoWidth = vt?.width ?: 0,
            nativeVideoHeight = vt?.height ?: 0
        )

        if (bitmap == null) {
            Toast.makeText(this, R.string.screenshot_error, Toast.LENGTH_SHORT).show()
            return
        }

        if (prefs.screenshotFlash) {
            triggerShutterFlash()
        }

        val format = prefs.screenshotFormat
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ScreenshotHelper.saveBitmapToGallery(this@PlayerActivity, bitmap, cropped, format)
            }
            if (result.success) {
                showScreenshotPreviewCard(result, scale)
            } else {
                Toast.makeText(
                    this@PlayerActivity,
                    "${getString(R.string.screenshot_error)}: ${result.error.orEmpty()}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showScreenshotPreviewCard(result: ScreenshotHelper.CaptureResult, scale: Float) {
        lastPreviewBitmap?.let { if (!it.isRecycled) it.recycle() }
        lastPreviewBitmap = result.previewBitmap
        lastScreenshotUri = result.savedUri

        if (result.previewBitmap != null) {
            binding.ivScreenshotThumb.setImageBitmap(result.previewBitmap)
            binding.ivScreenshotThumb.visibility = View.VISIBLE
        } else {
            binding.ivScreenshotThumb.visibility = View.GONE
        }

        binding.tvScreenshotTitle.text = if (result.croppedRegion) {
            "Снимок области (${String.format(Locale.US, "%.1fx", scale)})"
        } else {
            "Снимок кадра сохранён"
        }
        binding.tvScreenshotMeta.text = "${result.width}×${result.height} • Альбом SANXVID"

        binding.cardScreenshotPreview.visibility = View.VISIBLE
        handler.removeCallbacks(hideScreenshotPreviewRunnable)
        handler.postDelayed(hideScreenshotPreviewRunnable, 4500L)
    }

    private fun triggerShutterFlash() {
        binding.viewShutterFlash.visibility = View.VISIBLE
        binding.viewShutterFlash.alpha = 0.72f
        binding.viewShutterFlash.animate()
            .alpha(0f)
            .setDuration(180L)
            .withEndAction { binding.viewShutterFlash.visibility = View.GONE }
            .start()
    }

    private fun updatePlaylistButtons() {
        val hasPlaylist = playlistUris.size > 1
        binding.btnPrevVideo.visibility = if (hasPlaylist && playlistIndex > 0) View.VISIBLE else View.GONE
        binding.btnNextVideo.visibility = if (hasPlaylist && playlistIndex + 1 < playlistUris.size) View.VISIBLE else View.GONE
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        normalGestureHelper = PlayerGestureHelper(
            this,
            binding.gestureOverlay,
            object : PlayerGestureHelper.GestureListener {
                override fun isLocked(): Boolean = isLocked

                override fun onSingleTap() {
                    if (isLocked) {
                        binding.btnUnlock.visibility = View.VISIBLE
                        scheduleHideUnlockButton()
                    } else if (isReviewModeActive) {
                        isReviewBarVisible = !isReviewBarVisible
                        updateReviewUiState()
                    } else {
                        setControlsVisible(!isControlsVisible)
                    }
                }

                override fun onDoubleTapLeft() {
                    seekBy(-prefs.seekStepSeconds * 1000L)
                    showDoubleTapFeedback(left = true)
                }

                override fun onDoubleTapRight() {
                    seekBy(prefs.seekStepSeconds * 1000L)
                    showDoubleTapFeedback(left = false)
                }

                override fun onDoubleTapCenter() {
                    togglePlayPause()
                    showOsd(
                        if (mediaPlayer?.isPlaying == true) R.drawable.ic_play else R.drawable.ic_pause,
                        if (mediaPlayer?.isPlaying == true) "Воспроизведение" else "Пауза"
                    )
                }

                override fun onBrightnessStart(): Float {
                    val current = window.attributes.screenBrightness
                    if (current in 0f..1f) return current
                    val sys = runCatching {
                        Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
                    }.getOrDefault(0.5f)
                    return sys.coerceIn(0.05f, 1.0f)
                }

                override fun onBrightnessChange(newBrightness: Float) {
                    val lp = window.attributes
                    lp.screenBrightness = newBrightness
                    window.attributes = lp
                    val pct = (newBrightness * 100f).roundToInt().coerceIn(1, 100)
                    showOsd(R.drawable.ic_brightness, "$pct%", progress = pct, max = 100)
                }

                override fun onVolumeStart(): Float {
                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    return if (curVol >= maxVol && softwareVolumeBoost > 100) {
                        1f + (softwareVolumeBoost - 100) / 100f
                    } else {
                        curVol.toFloat() / maxVol.toFloat()
                    }
                }

                override fun onVolumeChange(newVolume: Float) {
                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    if (newVolume <= 1.0f) {
                        val targetSys = (newVolume * maxVol).roundToInt().coerceIn(0, maxVol)
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetSys, 0)
                        softwareVolumeBoost = 100
                        mediaPlayer?.setVolume(100)
                        val pct = (newVolume * 100f).roundToInt().coerceIn(0, 100)
                        showOsd(R.drawable.ic_volume, "$pct%", progress = pct, max = 100)
                    } else {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0)
                        softwareVolumeBoost = (newVolume * 100f).roundToInt().coerceIn(100, 200)
                        mediaPlayer?.setVolume(softwareVolumeBoost)
                        showOsd(
                            R.drawable.ic_volume,
                            "$softwareVolumeBoost%",
                            secondary = "Усиление звука",
                            progress = softwareVolumeBoost,
                            max = 200
                        )
                    }
                }

                override fun onSeekStart(): Long = mediaPlayer?.time ?: 0L

                override fun onSeekPreview(targetMs: Long, deltaMs: Long) {
                    val sign = if (deltaMs >= 0) "+" else "-"
                    val deltaStr = "$sign${FormatUtils.formatDuration(abs(deltaMs))}"
                    val totalStr = FormatUtils.formatDuration(mediaPlayer?.length ?: 0L)
                    showOsd(
                        if (deltaMs >= 0) R.drawable.ic_forward_10 else R.drawable.ic_replay_10,
                        FormatUtils.formatDuration(targetMs),
                        secondary = "$deltaStr  /  $totalStr"
                    )
                }

                override fun onSeekCommit(targetMs: Long) {
                    preciseFrameTimeMs = -1.0
                    mediaPlayer?.setTime(targetMs, false)
                }

                override fun getDurationMs(): Long = mediaPlayer?.length ?: 0L

                override fun onPinchZoom(zoomIn: Boolean) {
                    currentScaleIndex = if (zoomIn) 2 else 0
                    applyCurrentScaleMode()
                }

                override fun onLongPressStart() {
                    if (mediaPlayer?.isPlaying == true) {
                        mediaPlayer?.rate = 2.0f
                        binding.tvSpeedBoostBadge.visibility = View.VISIBLE
                    }
                }

                override fun onLongPressEnd() {
                    mediaPlayer?.rate = normalPlaybackRate
                    binding.tvSpeedBoostBadge.visibility = View.GONE
                }

                override fun onGestureEnd() {
                    handler.removeCallbacks(hideOsdRunnable)
                    handler.postDelayed(hideOsdRunnable, 700L)
                }

                override fun isBrightnessEnabled(): Boolean = prefs.gestureBrightness
                override fun isVolumeEnabled(): Boolean = prefs.gestureVolume
                override fun isVolumeBoostEnabled(): Boolean = prefs.volumeBoostEnabled
                override fun isSeekEnabled(): Boolean = prefs.gestureSeek
                override fun isDoubleTapEnabled(): Boolean = prefs.gestureDoubleTap
                override fun isLongPress2xEnabled(): Boolean = prefs.gestureLongPress2x
            }
        )

        zoomPanHelper = ZoomPanGestureHelper(
            context = this,
            containerView = binding.videoViewport,
            videoView = binding.vlcVideoLayout,
            callback = object : ZoomPanGestureHelper.Callback {
                override fun onTransformChanged(
                    scale: Float,
                    translationX: Float,
                    translationY: Float,
                    normLeft: Float,
                    normTop: Float,
                    normWidth: Float,
                    normHeight: Float
                ) {
                    val scaleStr = String.format(Locale.US, "%.1fx", scale)
                    binding.btnZoomReset.text = scaleStr
                    binding.tvZoomStatusBadge.text = "🔍 ЗУМ $scaleStr • жесты плеера отключены"
                    binding.zoomMinimap.updateViewport(scale, normLeft, normTop, normWidth, normHeight)
                    binding.zoomMinimap.visibility =
                        if (isZoomMode && scale > 1.15f && !isLocked) View.VISIBLE else View.GONE
                }

                override fun onSingleTap() {
                    isReviewBarVisible = !isReviewBarVisible
                    updateReviewUiState()
                }
            }
        )

        // Strict dispatcher: when Zoom Mode is active, normal gestures are 100% bypassed!
        binding.gestureOverlay.setOnTouchListener { v, event ->
            if (isLocked) {
                normalGestureHelper.onTouch(v, event)
            } else if (isZoomMode) {
                zoomPanHelper.onTouch(v, event)
            } else {
                normalGestureHelper.onTouch(v, event)
            }
        }
    }

    private fun togglePlayPause() {
        val player = mediaPlayer ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            preciseFrameTimeMs = -1.0
            player.play()
        }
    }

    private fun seekBy(deltaMs: Long) {
        val player = mediaPlayer ?: return
        val len = player.length
        if (len <= 0L) return
        preciseFrameTimeMs = -1.0
        val target = (player.time + deltaMs).coerceIn(0L, len)
        player.setTime(target, false)
    }

    private fun applyCurrentScaleMode() {
        val (scaleType, labelRes) = scaleModes[currentScaleIndex]
        mediaPlayer?.videoScale = scaleType
        showOsd(R.drawable.ic_aspect_ratio, getString(labelRes))
    }

    private fun showDoubleTapFeedback(left: Boolean) {
        val sec = prefs.seekStepSeconds
        binding.tvDoubleTapLeft.text = "⏪ -${sec}с"
        binding.tvDoubleTapRight.text = "+${sec}с ⏩"
        binding.tvDoubleTapLeft.visibility = if (left) View.VISIBLE else View.GONE
        binding.tvDoubleTapRight.visibility = if (left) View.GONE else View.VISIBLE
        handler.removeCallbacks(hideDoubleTapRunnable)
        handler.postDelayed(hideDoubleTapRunnable, 650L)
    }

    private fun showOsd(
        iconRes: Int,
        primary: String,
        secondary: String? = null,
        progress: Int? = null,
        max: Int = 100
    ) {
        binding.ivOsdIcon.setImageResource(iconRes)
        binding.tvOsdPrimary.text = primary
        if (secondary != null) {
            binding.tvOsdSecondary.text = secondary
            binding.tvOsdSecondary.visibility = View.VISIBLE
        } else {
            binding.tvOsdSecondary.visibility = View.GONE
        }
        if (progress != null) {
            binding.pbOsd.max = max
            binding.pbOsd.progress = progress
            binding.pbOsd.visibility = View.VISIBLE
        } else {
            binding.pbOsd.visibility = View.GONE
        }
        binding.layoutOsd.visibility = View.VISIBLE
        handler.removeCallbacks(hideOsdRunnable)
        handler.postDelayed(hideOsdRunnable, 1300L)
    }

    private fun setControlsVisible(visible: Boolean, focusTarget: View? = null) {
        isControlsVisible = visible
        binding.layoutControls.visibility = if (visible) View.VISIBLE else View.GONE
        handler.removeCallbacks(hideControlsRunnable)
        if (visible) {
            if (isTvMode || focusTarget != null) {
                val target = focusTarget ?: binding.btnPlayPause
                target.post {
                    if (isControlsVisible) {
                        target.requestFocus()
                    }
                }
            }
            if (mediaPlayer?.isPlaying == true) {
                scheduleHideControls()
            }
        } else {
            currentFocus?.clearFocus()
        }
    }

    private fun scheduleHideControls() {
        handler.removeCallbacks(hideControlsRunnable)
        val timeoutSec = prefs.hudTimeoutSeconds
        if (timeoutSec > 0 && mediaPlayer?.isPlaying == true && !isReviewModeActive) {
            handler.postDelayed(hideControlsRunnable, timeoutSec * 1000L)
        }
    }

    private fun scheduleHideUnlockButton() {
        handler.removeCallbacks(hideUnlockBtnRunnable)
        handler.postDelayed(hideUnlockBtnRunnable, 3000L)
    }

    // --- Android TV / Remote Control (D-Pad & Media Keys) ---

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val action = event.action

        // If TV screensaver is active, ANY remote key wakes up the screen without triggering side effects
        if (isScreensaverActive) {
            if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                dismissTvScreensaver()
            }
            return true
        }
        if (action == KeyEvent.ACTION_DOWN) {
            scheduleTvScreensaver()
        }

        // Always let system handle Volume & Power keys
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
        ) {
            return super.dispatchKeyEvent(event)
        }

        // If error overlay is visible, let D-Pad navigate Retry / Close naturally
        if (binding.layoutError.visibility == View.VISIBLE) {
            if (action == KeyEvent.ACTION_DOWN && binding.layoutError.findFocus() == null) {
                binding.btnErrorRetry.requestFocus()
            }
            return super.dispatchKeyEvent(event)
        }

        // Dedicated media transport keys always work regardless of HUD visibility
        if (action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (event.repeatCount == 0 && !isLocked) {
                        val wasPlaying = mediaPlayer?.isPlaying == true
                        togglePlayPause()
                        val willPlay = !wasPlaying
                        showOsd(
                            if (willPlay) R.drawable.ic_play else R.drawable.ic_pause,
                            if (willPlay) "Воспроизведение" else "Пауза"
                        )
                        if (!isReviewModeActive) setControlsVisible(true, binding.btnPlayPause)
                    }
                    return true
                }

                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    if (event.repeatCount == 0 && mediaPlayer?.isPlaying == false) {
                        preciseFrameTimeMs = -1.0
                        mediaPlayer?.play()
                        showOsd(R.drawable.ic_play, "Воспроизведение")
                    }
                    return true
                }

                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (event.repeatCount == 0 && mediaPlayer?.isPlaying == true) {
                        mediaPlayer?.pause()
                        showOsd(R.drawable.ic_pause, "Пауза")
                        if (!isReviewModeActive) setControlsVisible(true, binding.btnPlayPause)
                    }
                    return true
                }

                KeyEvent.KEYCODE_MEDIA_STOP -> {
                    if (event.repeatCount == 0) finish()
                    return true
                }

                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    if (!isLocked) handleRemoteSeekKey(direction = -1, repeatCount = event.repeatCount)
                    return true
                }

                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (!isLocked) handleRemoteSeekKey(direction = 1, repeatCount = event.repeatCount)
                    return true
                }

                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_INFO -> {
                    if (event.repeatCount == 0 && !isLocked) {
                        showProToolsMenu()
                    }
                    return true
                }

                KeyEvent.KEYCODE_CAPTIONS,
                KeyEvent.KEYCODE_C -> {
                    if (event.repeatCount == 0 && !isLocked) {
                        showSubtitlesDialog()
                    }
                    return true
                }

                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_CHANNEL_UP -> {
                    if (event.repeatCount == 0 && playlistIndex + 1 < playlistUris.size) {
                        saveCurrentProgress()
                        playlistIndex++
                        updatePlaylistButtons()
                        playMedia(playlistUris[playlistIndex], playlistTitles.getOrElse(playlistIndex) { "" })
                    }
                    return true
                }

                KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    if (event.repeatCount == 0 && playlistIndex > 0) {
                        saveCurrentProgress()
                        playlistIndex--
                        updatePlaylistButtons()
                        playMedia(playlistUris[playlistIndex], playlistTitles.getOrElse(playlistIndex) { "" })
                    }
                    return true
                }
            }
        } else if (action == KeyEvent.ACTION_UP) {
            if (keyCode == KeyEvent.KEYCODE_MEDIA_REWIND || keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                finishRemoteSeekOnRelease()
                return true
            }
        }

        // --- STATE A: HUD Pause / Controls Menu IS VISIBLE ---
        // Let D-Pad arrows & OK move freely across ALL menu buttons (Top bar, Center, SeekBar, Bottom bar)!
        if (isControlsVisible && !isLocked && !isReviewModeActive) {
            if (action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_BACK -> {
                        if (event.repeatCount == 0) {
                            setControlsVisible(false)
                        }
                        return true
                    }

                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN,
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        scheduleHideControls()
                        val focused = binding.layoutControls.findFocus()
                        if (focused == null) {
                            binding.btnPlayPause.requestFocus()
                            return true
                        }
                        // If SeekBar is focused and user presses Left/Right, seek smoothly by remote step
                        if (focused == binding.seekBar &&
                            (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                        ) {
                            handleRemoteSeekKey(
                                direction = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1,
                                repeatCount = event.repeatCount
                            )
                            return true
                        }
                        return super.dispatchKeyEvent(event)
                    }

                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER,
                    KeyEvent.KEYCODE_SPACE -> {
                        scheduleHideControls()
                        val focused = binding.layoutControls.findFocus()
                        if (focused == null || focused == binding.seekBar) {
                            if (event.repeatCount == 0) {
                                binding.btnPlayPause.requestFocus()
                                togglePlayPause()
                            }
                            return true
                        }
                        return super.dispatchKeyEvent(event)
                    }
                }
            } else if (action == KeyEvent.ACTION_UP) {
                if (remoteSeekActive &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                ) {
                    finishRemoteSeekOnRelease()
                    return true
                }
            }
            return super.dispatchKeyEvent(event)
        }

        // --- STATE B: HUD is HIDDEN (Fullscreen playback) ---
        // Direct remote shortcuts: OK = Pause + open menu, Left/Right = 30s progressive seek, Up/Down = open menu!
        if (action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_SPACE -> {
                    if (event.repeatCount == 0) {
                        if (isLocked) {
                            binding.btnUnlock.visibility = View.VISIBLE
                            binding.btnUnlock.requestFocus()
                            scheduleHideUnlockButton()
                            return true
                        }
                        val wasPlaying = mediaPlayer?.isPlaying == true
                        togglePlayPause()
                        val willPlay = !wasPlaying
                        showOsd(
                            if (willPlay) R.drawable.ic_play else R.drawable.ic_pause,
                            if (willPlay) "Воспроизведение" else "Пауза"
                        )
                        if (!isReviewModeActive) {
                            setControlsVisible(true, binding.btnPlayPause)
                        }
                    }
                    return true
                }

                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (!isLocked) {
                        handleRemoteSeekKey(direction = -1, repeatCount = event.repeatCount)
                    }
                    return true
                }

                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!isLocked) {
                        handleRemoteSeekKey(direction = 1, repeatCount = event.repeatCount)
                    }
                    return true
                }

                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (event.repeatCount == 0 && !isLocked) {
                        if (isReviewModeActive) {
                            isReviewBarVisible = !isReviewBarVisible
                            updateReviewUiState()
                        } else {
                            setControlsVisible(true, binding.btnPlayPause)
                        }
                    }
                    return true
                }

                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.repeatCount == 0 && !isLocked) {
                        if (isReviewModeActive) {
                            isReviewBarVisible = !isReviewBarVisible
                            updateReviewUiState()
                        } else {
                            setControlsVisible(true, binding.btnSubtitles)
                        }
                    }
                    return true
                }

                KeyEvent.KEYCODE_BACK -> {
                    if (event.repeatCount == 0 && isReviewModeActive) {
                        exitReviewAndZoomMode(showNormalControls = false)
                        return true
                    }
                }
            }
        } else if (action == KeyEvent.ACTION_UP) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                finishRemoteSeekOnRelease()
                return true
            }
        }

        return super.dispatchKeyEvent(event)
    }

    private fun finishRemoteSeekOnRelease() {
        if (!remoteSeekActive) return
        val heldMs = System.currentTimeMillis() - remoteSeekHoldStartTimeMs
        handler.removeCallbacks(remoteSeekCommitRunnable)
        if (heldMs > 350L) {
            commitRemoteSeek()
        } else {
            handler.postDelayed(remoteSeekCommitRunnable, 320L)
        }
    }

    /**
     * Progressive remote-control seek:
     * - Single tap = prefs.remoteSeekStepSeconds (default 30s)
     * - Holding Left/Right progressively accelerates: 1x -> 2x -> 4x -> 10x!
     * - Commits a single clean seek on release so online streams never stutter.
     */
    private fun handleRemoteSeekKey(direction: Int, repeatCount: Int) {
        val player = mediaPlayer ?: return
        val nowMs = System.currentTimeMillis()

        if (!remoteSeekActive || remoteSeekDirection != direction) {
            remoteSeekActive = true
            remoteSeekDirection = direction
            remoteSeekHoldStartTimeMs = nowMs
            remoteSeekBasePosMs = player.time.coerceAtLeast(0L)
            remoteSeekTargetMs = remoteSeekBasePosMs
        } else if (repeatCount == 0) {
            remoteSeekHoldStartTimeMs = nowMs
        }

        val heldDurationMs = nowMs - remoteSeekHoldStartTimeMs
        val baseStepMs = prefs.remoteSeekStepSeconds * 1000L

        val (multiplier, stepMs) = when {
            repeatCount == 0 -> 1 to baseStepMs
            heldDurationMs < 1500L -> 1 to baseStepMs
            heldDurationMs < 3500L -> 2 to (baseStepMs * 2L)
            heldDurationMs < 6000L -> 4 to (baseStepMs * 4L)
            else -> 10 to (baseStepMs * 10L)
        }

        val len = player.length
        val nextTarget = remoteSeekTargetMs + (direction * stepMs)
        remoteSeekTargetMs = if (len > 0L) {
            nextTarget.coerceIn(0L, len)
        } else {
            nextTarget.coerceAtLeast(0L)
        }

        val deltaMs = remoteSeekTargetMs - remoteSeekBasePosMs
        val sign = if (deltaMs >= 0L) "+" else "-"
        val speedTag = if (multiplier > 1) "  (×$multiplier)" else ""
        val totalPart = if (len > 0L) "  /  ${FormatUtils.formatDuration(len)}" else ""

        binding.tvCurrentTime.text = FormatUtils.formatDuration(remoteSeekTargetMs)
        if (len > 0L) {
            val pct = ((remoteSeekTargetMs.toDouble() / len.toDouble()) * 1000.0)
                .roundToInt().coerceIn(0, 1000)
            binding.seekBar.progress = pct
        }

        showOsd(
            iconRes = if (direction > 0) R.drawable.ic_forward_10 else R.drawable.ic_replay_10,
            primary = FormatUtils.formatDuration(remoteSeekTargetMs),
            secondary = "$sign${FormatUtils.formatDuration(abs(deltaMs))}$speedTag$totalPart",
            progress = if (len > 0L) ((remoteSeekTargetMs * 100L) / len).toInt().coerceIn(0, 100) else null,
            max = 100
        )

        handler.removeCallbacks(remoteSeekCommitRunnable)
        handler.postDelayed(remoteSeekCommitRunnable, 450L)
    }

    private fun commitRemoteSeek() {
        handler.removeCallbacks(remoteSeekCommitRunnable)
        if (!remoteSeekActive) return
        val target = remoteSeekTargetMs
        remoteSeekActive = false
        remoteSeekDirection = 0
        preciseFrameTimeMs = -1.0
        mediaPlayer?.setTime(target, false)
    }

    // --- PRO Tools: Equalizer, Video Filters & Mirror, A-B Loop, Bookmarks, Media Info ---

    private fun showProToolsMenu() {
        val abLabel = when {
            abLoopStartMs < 0L -> "🔁 A–B Повтор: Поставить точку A"
            abLoopEndMs < 0L -> "🔁 A–B Повтор: Поставить точку B (A = ${FormatUtils.formatDuration(abLoopStartMs)})"
            else -> "🔁 A–B Повтор: Сбросить (${FormatUtils.formatDuration(abLoopStartMs)} → ${FormatUtils.formatDuration(abLoopEndMs)})"
        }
        val camripLabel = if (prefs.camripModeEnabled) {
            "🎞 Режим «Экранка» (90-е): ВКЛ"
        } else {
            "🎞 Режим «Экранка» (90-е): ВЫКЛ"
        }
        val dspLabel = when {
            prefs.audioPassthrough -> "🔊 Обработчик звука: HDMI Passthrough"
            prefs.audioDspMode == 1 -> "🔊 Обработчик звука: Ночной (Компрессор)"
            prefs.audioDspMode == 2 -> "🔊 Обработчик звука: Усиление голоса"
            prefs.audioDspMode == 3 -> "🔊 Обработчик звука: Нормализация"
            prefs.audioDspMode == 4 -> "🔊 Обработчик звука: 3D Пространственный"
            else -> "🔊 Обработчик звука (DSP): Выкл"
        }
        val visLabel = when (prefs.audioVisualizerMode) {
            1 -> "✨ Визуализация звука: Неоновый спектр"
            2 -> "✨ Визуализация звука: Космический варп"
            else -> "✨ Визуализация звука: Выкл"
        }
        val items = arrayOf(
            "🎛 Эквалайзер и задержка звука",
            dspLabel,
            visLabel,
            "🎨 Цвет, контраст, ночной режим и зеркало",
            abLabel,
            "🔖 Закладки (Таймкоды для обзора)",
            camripLabel,
            "📊 Инфо о видео (Кодек / FPS / Битрейт)",
            "⏱ Таймер сна",
            "⚙ Настройки SANXVID"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Инструменты SANXVID PRO")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showEqualizerDialog()
                    1 -> showAudioDspDialog()
                    2 -> showAudioVisualizerDialog()
                    3 -> showVideoFilterDialog()
                    4 -> toggleAbLoopPoint()
                    5 -> showBookmarksDialog()
                    6 -> {
                        val next = !prefs.camripModeEnabled
                        prefs.camripModeEnabled = next
                        binding.camripOverlayView.setCamripEnabled(next)
                        binding.camripOverlayView.setVideoPlaying(mediaPlayer?.isPlaying == true)
                        showOsd(
                            R.drawable.ic_frame_mode,
                            if (next) "Режим «Экранка» включён" else "Режим «Экранка» выключен"
                        )
                    }
                    7 -> showMediaInfoDialog()
                    8 -> showSleepTimerDialog()
                    9 -> startActivity(Intent(this, SettingsActivity::class.java))
                }
            }
            .show()
    }

    private fun showAudioDspDialog() {
        val labels = arrayOf(
            "Выкл (Чистый звук)",
            "🌙 Ночной режим (Компрессор ДД — тише взрывы, громче речь)",
            "🗣 Усиление голоса / диалогов",
            "🔊 Нормализация громкости (NormVol)",
            "🎧 3D Пространственный звук (Spatializer)"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("🔊 Обработчик звука (DSP)")
            .setSingleChoiceItems(labels, prefs.audioDspMode) { dialog, which ->
                prefs.audioDspMode = which
                if (which > 0 && prefs.audioPassthrough) {
                    prefs.audioPassthrough = false
                }
                dialog.dismiss()
                reloadAudioEngineAtCurrentPosition()
                showOsd(R.drawable.ic_volume, labels[which].substringBefore(" ("))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAudioVisualizerDialog() {
        val labels = arrayOf(
            "Выкл",
            "🌊 Неоновый спектр (40 полос + волны)",
            "🌌 Космический варп (3D звёзды + плазма)"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("✨ Визуализация звука")
            .setSingleChoiceItems(labels, prefs.audioVisualizerMode) { dialog, which ->
                prefs.audioVisualizerMode = which
                applyAudioVisualizerMode()
                dialog.dismiss()
                showOsd(R.drawable.ic_equalizer, labels[which].substringBefore(" ("))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // --- 1. 10-Band Audio Equalizer (LibVLC) + Live Bluetooth Audio Delay ---

    private fun applySavedEqualizer() {
        val player = mediaPlayer ?: return
        if (!prefs.eqEnabled) {
            // If Voice/Dialogue Clarity DSP mode is selected, apply a clean vocal-presence EQ boost
            if (prefs.audioDspMode == 2 && !prefs.audioPassthrough) {
                val bandCount = MediaPlayer.Equalizer.getBandCount()
                val voiceEq = MediaPlayer.Equalizer.create()
                voiceEq.setPreAmp(2.0f)
                // 60Hz, 170Hz, 310Hz, 600Hz, 1kHz, 3kHz, 6kHz, 12kHz, 14kHz, 16kHz
                val voiceCurve = floatArrayOf(-3f, -2f, 0f, 2f, 4.5f, 6f, 4f, 1.5f, 0f, -1f)
                for (i in 0 until bandCount) {
                    voiceEq.setAmp(i, voiceCurve.getOrElse(i) { 0f })
                }
                activeEqualizer = voiceEq
                player.setEqualizer(voiceEq)
                binding.btnEqualizer.setColorFilter(ContextCompat.getColor(this, R.color.accent_cyan))
                return
            }
            player.setEqualizer(null)
            activeEqualizer = null
            binding.btnEqualizer.clearColorFilter()
            return
        }
        val bandCount = MediaPlayer.Equalizer.getBandCount()
        val eq = MediaPlayer.Equalizer.create()
        eq.setPreAmp(prefs.eqPreamp)
        val savedBands = prefs.getEqBands(bandCount)
        for (i in 0 until bandCount) {
            eq.setAmp(i, savedBands[i])
        }
        activeEqualizer = eq
        player.setEqualizer(eq)
        binding.btnEqualizer.setColorFilter(ContextCompat.getColor(this, R.color.accent_cyan))
    }

    private fun showEqualizerDialog() {
        val player = mediaPlayer ?: return
        val b = DialogEqualizerBinding.inflate(layoutInflater)
        val bandCount = MediaPlayer.Equalizer.getBandCount()
        val presetCount = MediaPlayer.Equalizer.getPresetCount()
        val currentBands = prefs.getEqBands(bandCount)
        var eqEnabled = prefs.eqEnabled
        var preamp = prefs.eqPreamp

        val bandSeeks = mutableListOf<SeekBar>()
        val bandLabels = mutableListOf<TextView>()

        fun pushEqualizerToPlayer() {
            prefs.eqEnabled = eqEnabled
            prefs.eqPreamp = preamp
            prefs.saveEqBands(currentBands)
            if (!eqEnabled) {
                player.setEqualizer(null)
                activeEqualizer = null
                binding.btnEqualizer.clearColorFilter()
            } else {
                val eq = MediaPlayer.Equalizer.create()
                eq.setPreAmp(preamp)
                for (i in 0 until bandCount) {
                    eq.setAmp(i, currentBands[i])
                }
                activeEqualizer = eq
                player.setEqualizer(eq)
                binding.btnEqualizer.setColorFilter(ContextCompat.getColor(this, R.color.accent_cyan))
            }
        }

        b.switchEqEnabled.isChecked = eqEnabled
        b.switchEqEnabled.setOnCheckedChangeListener { _, checked ->
            eqEnabled = checked
            pushEqualizerToPlayer()
        }

        // Preamp slider (-20..+20 dB mapped to 0..40)
        b.seekPreamp.progress = (preamp + 20f).roundToInt().coerceIn(0, 40)
        b.tvPreampVal.text = String.format(Locale.US, "%+.0f дБ", preamp)
        b.seekPreamp.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    preamp = (progress - 20).toFloat()
                    b.tvPreampVal.text = String.format(Locale.US, "%+.0f дБ", preamp)
                    if (!eqEnabled) {
                        eqEnabled = true
                        b.switchEqEnabled.isChecked = true
                    }
                    pushEqualizerToPlayer()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })

        // Build 10 frequency band sliders dynamically
        for (i in 0 until bandCount) {
            val freq = MediaPlayer.Equalizer.getBandFrequency(i)
            val freqLabel = if (freq >= 1000f) {
                String.format(Locale.US, "%.0f кГц", freq / 1000f)
            } else {
                String.format(Locale.US, "%.0f Гц", freq)
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, 4, 0, 4)
            }
            val tvFreq = TextView(this).apply {
                text = freqLabel
                setTextColor(ContextCompat.getColor(this@PlayerActivity, R.color.text_secondary))
                textSize = 11f
                layoutParams = LinearLayout.LayoutParams(
                    (58 * resources.displayMetrics.density).toInt(),
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val tvDb = TextView(this).apply {
                text = String.format(Locale.US, "%+.0f", currentBands[i])
                setTextColor(ContextCompat.getColor(this@PlayerActivity, R.color.text_primary))
                textSize = 11f
                gravity = android.view.Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    (36 * resources.displayMetrics.density).toInt(),
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val seek = SeekBar(this).apply {
                max = 40
                progress = (currentBands[i] + 20f).roundToInt().coerceIn(0, 40)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                        if (fromUser) {
                            currentBands[i] = (p - 20).toFloat()
                            tvDb.text = String.format(Locale.US, "%+.0f", currentBands[i])
                            prefs.eqPresetIndex = -1
                            if (!eqEnabled) {
                                eqEnabled = true
                                b.switchEqEnabled.isChecked = true
                            }
                            pushEqualizerToPlayer()
                        }
                    }

                    override fun onStartTrackingTouch(s: SeekBar) = Unit
                    override fun onStopTrackingTouch(s: SeekBar) = Unit
                })
            }

            bandSeeks.add(seek)
            bandLabels.add(tvDb)
            row.addView(tvFreq)
            row.addView(seek)
            row.addView(tvDb)
            b.containerEqBands.addView(row)
        }

        // Build preset chips
        for (pIdx in 0 until presetCount) {
            val presetName = MediaPlayer.Equalizer.getPresetName(pIdx) ?: "Preset $pIdx"
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = presetName
                isCheckable = true
                isChecked = pIdx == prefs.eqPresetIndex
                setOnClickListener {
                    val presetEq = MediaPlayer.Equalizer.createFromPreset(pIdx)
                    prefs.eqPresetIndex = pIdx
                    eqEnabled = true
                    b.switchEqEnabled.isChecked = true
                    preamp = presetEq.preAmp
                    b.seekPreamp.progress = (preamp + 20f).roundToInt().coerceIn(0, 40)
                    b.tvPreampVal.text = String.format(Locale.US, "%+.0f дБ", preamp)
                    for (i in 0 until bandCount) {
                        val amp = presetEq.getAmp(i)
                        currentBands[i] = amp
                        bandSeeks[i].progress = (amp + 20f).roundToInt().coerceIn(0, 40)
                        bandLabels[i].text = String.format(Locale.US, "%+.0f", amp)
                    }
                    pushEqualizerToPlayer()
                }
            }
            b.chipGroupEqPresets.addView(chip)
        }

        // Live Audio Delay Controls (Bluetooth sync)
        fun updateAudioDelayLabel() {
            val ms = player.audioDelay / 1000L
            b.tvLiveAudioDelay.text = String.format(Locale.US, "Задержка звука (Bluetooth): %+d мс", ms)
        }
        updateAudioDelayLabel()

        b.btnAudDelayMinus100.setOnClickListener {
            player.setAudioDelay(player.audioDelay - 100_000L)
            updateAudioDelayLabel()
        }
        b.btnAudDelayMinus50.setOnClickListener {
            player.setAudioDelay(player.audioDelay - 50_000L)
            updateAudioDelayLabel()
        }
        b.btnAudDelayReset.setOnClickListener {
            player.setAudioDelay(0L)
            updateAudioDelayLabel()
        }
        b.btnAudDelayPlus50.setOnClickListener {
            player.setAudioDelay(player.audioDelay + 50_000L)
            updateAudioDelayLabel()
        }
        b.btnAudDelayPlus100.setOnClickListener {
            player.setAudioDelay(player.audioDelay + 100_000L)
            updateAudioDelayLabel()
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("🎛 Эквалайзер и звук")
            .setView(b.root)
            .setNeutralButton("Сбросить") { _, _ ->
                eqEnabled = false
                preamp = 0f
                prefs.eqPresetIndex = -1
                for (i in 0 until bandCount) currentBands[i] = 0f
                pushEqualizerToPlayer()
            }
            .setPositiveButton(R.string.close, null)
            .show()
    }

    // --- 2. Real-time Video Color Correction, Night Filter & Mirror Flip ---

    private fun applyVideoColorConfig() {
        VideoFilterHelper.applyToView(binding.videoViewport, colorConfig)
        if (::zoomPanHelper.isInitialized) {
            zoomPanHelper.setMirrored(colorConfig.mirrored)
        }
        if (colorConfig.isDefault()) {
            binding.btnVideoFilter.clearColorFilter()
        } else {
            binding.btnVideoFilter.setColorFilter(ContextCompat.getColor(this, R.color.accent_cyan))
        }
    }

    private fun showVideoFilterDialog() {
        val b = DialogVideoFilterBinding.inflate(layoutInflater)

        fun syncUiFromConfig() {
            b.seekFilterBrightness.progress = ((colorConfig.brightness + 0.4f) * 100f).roundToInt().coerceIn(0, 80)
            b.tvFilterBrightness.text = "Яркость: ${(colorConfig.brightness * 100f).roundToInt()}%"

            b.seekFilterContrast.progress = ((colorConfig.contrast - 0.5f) * 100f).roundToInt().coerceIn(0, 150)
            b.tvFilterContrast.text = "Контраст: ${(colorConfig.contrast * 100f).roundToInt()}%"

            b.seekFilterSaturation.progress = (colorConfig.saturation * 100f).roundToInt().coerceIn(0, 200)
            b.tvFilterSaturation.text = "Насыщенность: ${(colorConfig.saturation * 100f).roundToInt()}%"

            b.seekFilterWarmth.progress = (colorConfig.warmth * 100f).roundToInt().coerceIn(0, 100)
            b.tvFilterWarmth.text = "Тёплый ночной фильтр (защита глаз): ${(colorConfig.warmth * 100f).roundToInt()}%"

            b.switchMirrorVideo.isChecked = colorConfig.mirrored
        }
        syncUiFromConfig()

        fun applyPreset(preset: VideoColorConfig) {
            colorConfig = preset.copy(mirrored = colorConfig.mirrored)
            syncUiFromConfig()
            applyVideoColorConfig()
        }

        b.btnPresetStandard.setOnClickListener { applyPreset(VideoColorConfig.STANDARD) }
        b.btnPresetDarkBoost.setOnClickListener { applyPreset(VideoColorConfig.DARK_SCENES_BOOST) }
        b.btnPresetCinema.setOnClickListener { applyPreset(VideoColorConfig.CINEMA_VIVID) }
        b.btnPresetNight.setOnClickListener { applyPreset(VideoColorConfig.NIGHT_WARM) }
        b.btnPresetNoir.setOnClickListener { applyPreset(VideoColorConfig.NOIR_BW) }

        b.seekFilterBrightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    colorConfig = colorConfig.copy(brightness = (p / 100f) - 0.4f)
                    b.tvFilterBrightness.text = "Яркость: ${(colorConfig.brightness * 100f).roundToInt()}%"
                    applyVideoColorConfig()
                }
            }

            override fun onStartTrackingTouch(s: SeekBar) = Unit
            override fun onStopTrackingTouch(s: SeekBar) = Unit
        })

        b.seekFilterContrast.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    colorConfig = colorConfig.copy(contrast = 0.5f + (p / 100f))
                    b.tvFilterContrast.text = "Контраст: ${(colorConfig.contrast * 100f).roundToInt()}%"
                    applyVideoColorConfig()
                }
            }

            override fun onStartTrackingTouch(s: SeekBar) = Unit
            override fun onStopTrackingTouch(s: SeekBar) = Unit
        })

        b.seekFilterSaturation.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    colorConfig = colorConfig.copy(saturation = p / 100f)
                    b.tvFilterSaturation.text = "Насыщенность: ${(colorConfig.saturation * 100f).roundToInt()}%"
                    applyVideoColorConfig()
                }
            }

            override fun onStartTrackingTouch(s: SeekBar) = Unit
            override fun onStopTrackingTouch(s: SeekBar) = Unit
        })

        b.seekFilterWarmth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    colorConfig = colorConfig.copy(warmth = p / 100f)
                    b.tvFilterWarmth.text = "Тёплый ночной фильтр (защита глаз): $p%"
                    applyVideoColorConfig()
                }
            }

            override fun onStartTrackingTouch(s: SeekBar) = Unit
            override fun onStopTrackingTouch(s: SeekBar) = Unit
        })

        b.switchMirrorVideo.setOnCheckedChangeListener { _, checked ->
            colorConfig = colorConfig.copy(mirrored = checked)
            applyVideoColorConfig()
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("🎨 Цвет, ночной режим и зеркало")
            .setView(b.root)
            .setNeutralButton("Сбросить") { _, _ ->
                colorConfig = VideoColorConfig.STANDARD
                applyVideoColorConfig()
            }
            .setPositiveButton(R.string.close, null)
            .show()
    }

    // --- 3. A-B Segment Loop ---

    private fun toggleAbLoopPoint() {
        val player = mediaPlayer ?: return
        val now = player.time.coerceAtLeast(0L)
        when {
            abLoopStartMs < 0L -> {
                abLoopStartMs = now
                abLoopEndMs = -1L
                updateAbLoopBadge()
                showOsd(R.drawable.ic_ab_loop, "Точка A: ${FormatUtils.formatDuration(now)}", secondary = "Выберите точку B в меню")
            }

            abLoopEndMs < 0L -> {
                if (now <= abLoopStartMs + 500L) {
                    Toast.makeText(this, "Точка B должна быть позже точки A", Toast.LENGTH_SHORT).show()
                    return
                }
                abLoopEndMs = now
                updateAbLoopBadge()
                player.setTime(abLoopStartMs, false)
                showOsd(
                    R.drawable.ic_ab_loop,
                    "A–B повтор активен",
                    secondary = "${FormatUtils.formatDuration(abLoopStartMs)} → ${FormatUtils.formatDuration(abLoopEndMs)}"
                )
            }

            else -> {
                clearAbLoop()
                showOsd(R.drawable.ic_ab_loop, "A–B повтор выключен")
            }
        }
    }

    private fun clearAbLoop() {
        abLoopStartMs = -1L
        abLoopEndMs = -1L
        updateAbLoopBadge()
    }

    private fun updateAbLoopBadge() {
        when {
            abLoopStartMs < 0L -> binding.tvAbLoopBadge.visibility = View.GONE
            abLoopEndMs < 0L -> {
                binding.tvAbLoopBadge.text = "🔁 Точка A: ${FormatUtils.formatDuration(abLoopStartMs)} → …  ✕"
                binding.tvAbLoopBadge.visibility = View.VISIBLE
            }

            else -> {
                binding.tvAbLoopBadge.text =
                    "🔁 A–B: ${FormatUtils.formatDuration(abLoopStartMs)} → ${FormatUtils.formatDuration(abLoopEndMs)}  ✕"
                binding.tvAbLoopBadge.visibility = View.VISIBLE
            }
        }
    }

    // --- 4. Video Bookmarks / Film Review Timecodes ---

    private fun showBookmarksDialog() {
        val player = mediaPlayer ?: return
        if (currentUriString.isBlank()) return
        val b = DialogBookmarksBinding.inflate(layoutInflater)
        val nowMs = player.time.coerceAtLeast(0L)
        b.tvBookmarkCurrentTime.text = "Текущая позиция: ${FormatUtils.formatDuration(nowMs)}"

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("🔖 Закладки и таймкоды")
            .setView(b.root)
            .setNeutralButton("Скопировать таймкоды") { _, _ ->
                val list = prefs.getBookmarks(currentUriString)
                if (list.isEmpty()) {
                    Toast.makeText(this, "Нет закладок для копирования", Toast.LENGTH_SHORT).show()
                } else {
                    val text = buildString {
                        appendLine(currentTitle)
                        for (bm in list) {
                            val label = bm.note.ifBlank { "Момент" }
                            appendLine("${FormatUtils.formatDuration(bm.timeMs)} — $label")
                        }
                    }.trim()
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("SANXVID Timecodes", text))
                    Toast.makeText(this, "Таймкоды скопированы в буфер обмена!", Toast.LENGTH_SHORT).show()
                }
            }
            .setPositiveButton(R.string.close, null)
            .create()

        fun renderList() {
            b.containerBookmarks.removeAllViews()
            val list = prefs.getBookmarks(currentUriString)
            b.tvNoBookmarks.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            for (bm in list) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(8, 10, 8, 10)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        player.setTime(bm.timeMs, false)
                        dialog.dismiss()
                        showOsd(R.drawable.ic_bookmark_add, FormatUtils.formatDuration(bm.timeMs), secondary = bm.note.ifBlank { null })
                    }
                }
                val tvTime = TextView(this).apply {
                    text = FormatUtils.formatDuration(bm.timeMs)
                    setTextColor(ContextCompat.getColor(this@PlayerActivity, R.color.accent_cyan))
                    textSize = 13f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, 0, 16, 0)
                }
                val tvNote = TextView(this).apply {
                    text = bm.note.ifBlank { "Закладка" }
                    setTextColor(ContextCompat.getColor(this@PlayerActivity, R.color.text_primary))
                    textSize = 14f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val btnDel = ImageButton(this).apply {
                    setImageResource(R.drawable.ic_delete)
                    background = null
                    setColorFilter(ContextCompat.getColor(this@PlayerActivity, R.color.text_secondary))
                    setOnClickListener {
                        prefs.removeBookmark(currentUriString, bm.id)
                        renderList()
                    }
                }
                row.addView(tvTime)
                row.addView(tvNote)
                row.addView(btnDel)
                b.containerBookmarks.addView(row)
            }
        }
        renderList()

        b.btnAddBookmark.setOnClickListener {
            val note = b.etBookmarkNote.text?.toString().orEmpty().trim()
            val t = player.time.coerceAtLeast(0L)
            prefs.addBookmark(currentUriString, t, note)
            b.etBookmarkNote.setText("")
            renderList()
            Toast.makeText(this, "Закладка сохранена (${FormatUtils.formatDuration(t)})", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
    }

    // --- 5. Stats for Nerds / Media Inspector ---

    private fun showMediaInfoDialog() {
        val player = mediaPlayer ?: return
        val vt = player.currentVideoTrack
        val media = player.media
        val stats = media?.stats
        val fps = getVideoFps()

        val sb = StringBuilder()
        sb.appendLine("Файл / Поток: $currentTitle")
        sb.appendLine("Тип: ${if (isOnlineStream) "Онлайн-поток (${FormatUtils.detectProtocolBadge(currentUriString)})" else "Локальный файл"}")
        sb.appendLine("Длительность: ${FormatUtils.formatDuration(player.length)}")
        sb.appendLine()
        sb.appendLine("— ВИДЕО —")
        if (vt != null) {
            sb.appendLine("Разрешение: ${vt.width} × ${vt.height}")
            sb.appendLine("Частота кадров: ${String.format(Locale.US, "%.2f", fps)} fps")
            sb.appendLine("Кодек: ${vt.codec ?: vt.originalCodec ?: "Неизвестно"}")
            if (vt.bitrate > 0) {
                sb.appendLine("Битрейт: ${vt.bitrate / 1000} Кбит/с")
            }
        } else {
            sb.appendLine("Нет активной видеодорожки")
        }

        sb.appendLine()
        sb.appendLine("— АУДИО И СУБТИТРЫ —")
        val audioCount = (player.audioTracks?.count { it.id != -1 }) ?: 0
        val subCount = (player.spuTracks?.count { it.id != -1 }) ?: 0
        sb.appendLine("Аудиодорожек: $audioCount")
        sb.appendLine("Дорожек субтитров: $subCount")
        sb.appendLine("Громкость / Буст: $softwareVolumeBoost%")
        sb.appendLine("Эквалайзер: ${if (prefs.eqEnabled) "Включён" else "Выключен"}")

        if (media != null) {
            val trackCount = media.trackCount
            for (i in 0 until trackCount) {
                val tr = media.getTrack(i)
                if (tr is IMedia.AudioTrack) {
                    sb.appendLine("Аудиокодек: ${tr.codec ?: tr.originalCodec ?: "?"} • ${tr.channels} кан. • ${tr.rate} Гц")
                    break
                }
            }
        }

        if (stats != null) {
            sb.appendLine()
            sb.appendLine("— СТАТИСТИКА ДЕКОДЕРА —")
            sb.appendLine("Отображено кадров: ${stats.displayedPictures}")
            sb.appendLine("Пропущено кадров: ${stats.lostPictures}")
            sb.appendLine("Прочитано данных: ${FormatUtils.formatSize(stats.readBytes.toLong())}")
        }
        media?.release()

        MaterialAlertDialogBuilder(this)
            .setTitle("📊 Информация о видео")
            .setMessage(sb.toString().trim())
            .setPositiveButton(R.string.close, null)
            .show()
    }

    // --- Dialogs: Subtitles, Audio, Speed, Sleep Timer ---

    private fun showSubtitlesDialog() {
        val player = mediaPlayer ?: return
        val dialogBinding = DialogSubtitlesBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.subtitles_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.close, null)
            .create()

        val currentSpu = player.spuTrack
        val tracks = player.spuTracks

        val offRb = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.subtitles_off)
            isChecked = currentSpu == -1
            setOnClickListener { player.setSpuTrack(-1) }
        }
        dialogBinding.rgSubtitleTracks.addView(offRb)

        if (tracks != null && tracks.isNotEmpty()) {
            for (track in tracks) {
                if (track.id == -1) continue
                val rb = RadioButton(this).apply {
                    id = View.generateViewId()
                    text = track.name?.takeIf { it.isNotBlank() } ?: "Субтитры #${track.id}"
                    isChecked = track.id == currentSpu
                    setOnClickListener { player.setSpuTrack(track.id) }
                }
                dialogBinding.rgSubtitleTracks.addView(rb)
            }
        }

        dialogBinding.btnLoadExternalSub.setOnClickListener {
            dialog.dismiss()
            pickSubtitleLauncher.launch(arrayOf("*/*"))
        }

        dialogBinding.btnLoadOnlineSub.setOnClickListener {
            dialog.dismiss()
            showOnlineSubtitleUrlDialog()
        }

        fun updateDelayLabel() {
            val sec = player.spuDelay / 1_000_000.0
            dialogBinding.tvSubDelayValue.text =
                String.format(Locale.US, "%s: %+.1f сек", getString(R.string.subtitle_delay), sec)
        }
        updateDelayLabel()

        dialogBinding.btnDelayMinus500.setOnClickListener {
            player.setSpuDelay(player.spuDelay - 500_000L)
            updateDelayLabel()
        }
        dialogBinding.btnDelayMinus100.setOnClickListener {
            player.setSpuDelay(player.spuDelay - 100_000L)
            updateDelayLabel()
        }
        dialogBinding.btnDelayReset.setOnClickListener {
            player.setSpuDelay(0L)
            updateDelayLabel()
        }
        dialogBinding.btnDelayPlus100.setOnClickListener {
            player.setSpuDelay(player.spuDelay + 100_000L)
            updateDelayLabel()
        }
        dialogBinding.btnDelayPlus500.setOnClickListener {
            player.setSpuDelay(player.spuDelay + 500_000L)
            updateDelayLabel()
        }

        when (prefs.subtitleRelFontSize) {
            20 -> dialogBinding.chipSizeSmall.isChecked = true
            13 -> dialogBinding.chipSizeLarge.isChecked = true
            10 -> dialogBinding.chipSizeHuge.isChecked = true
            else -> dialogBinding.chipSizeNormal.isChecked = true
        }
        dialogBinding.chipGroupSubSize.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            prefs.subtitleRelFontSize = when (id) {
                R.id.chipSizeSmall -> 20
                R.id.chipSizeLarge -> 13
                R.id.chipSizeHuge -> 10
                else -> 16
            }
        }

        when (prefs.subtitleColor) {
            16776960 -> dialogBinding.chipColorYellow.isChecked = true
            65535 -> dialogBinding.chipColorCyan.isChecked = true
            else -> dialogBinding.chipColorWhite.isChecked = true
        }
        dialogBinding.chipGroupSubColor.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            prefs.subtitleColor = when (id) {
                R.id.chipColorYellow -> 16776960
                R.id.chipColorCyan -> 65535
                else -> 16777215
            }
        }

        dialogBinding.btnApplySubStyleNow.setOnClickListener {
            dialog.dismiss()
            reloadEnginePreservingPosition()
        }

        dialog.show()
    }

    private fun showOnlineSubtitleUrlDialog() {
        val input = EditText(this).apply {
            hint = "https://example.com/subtitles.srt"
            setPadding(48, 32, 48, 32)
            setSingleLine(true)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Субтитры по ссылке (URL)")
            .setView(input)
            .setNeutralButton(R.string.btn_paste) { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                val url = FormatUtils.extractUrlFromText(clip) ?: clip.trim()
                if (url.isNotBlank()) {
                    loadOnlineSubtitle(url)
                } else {
                    Toast.makeText(this, R.string.clipboard_empty, Toast.LENGTH_SHORT).show()
                }
            }
            .setPositiveButton("Загрузить") { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                val url = FormatUtils.extractUrlFromText(raw) ?: raw
                if (!FormatUtils.isNetworkUrl(url)) {
                    Toast.makeText(this, R.string.invalid_url, Toast.LENGTH_SHORT).show()
                } else {
                    loadOnlineSubtitle(url)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun loadOnlineSubtitle(url: String) {
        Toast.makeText(this, "Загрузка субтитров…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val cachedUri = withContext(Dispatchers.IO) {
                SubtitleHelper.downloadSubtitleFromUrl(
                    this@PlayerActivity,
                    url,
                    currentUserAgent.ifBlank { prefs.defaultUserAgent }
                )
            }
            if (cachedUri == null) {
                Toast.makeText(this@PlayerActivity, R.string.subtitle_load_error, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val ok = mediaPlayer?.addSlave(IMedia.Slave.Type.Subtitle, cachedUri, true) == true
            Toast.makeText(
                this@PlayerActivity,
                if (ok) R.string.subtitle_loaded else R.string.subtitle_load_error,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun reloadEnginePreservingPosition() {
        val pos = mediaPlayer?.time?.coerceAtLeast(0L) ?: 0L
        val wasPlaying = mediaPlayer?.isPlaying == true
        val uri = currentUriString
        val title = currentTitle
        if (uri.isBlank()) return

        mediaPlayer?.apply {
            stop()
            detachViews()
            release()
        }
        mediaPlayer = null
        libVLC?.release()
        libVLC = null

        initVlcEngine()
        prefs.savePosition(uri, pos, mediaPlayer?.length ?: 0L)
        playMedia(uri, title)
        pendingResumePosition = pos
        hasAppliedResume = false
        if (!wasPlaying) {
            handler.postDelayed({ mediaPlayer?.pause() }, 450L)
        }
        showOsd(R.drawable.ic_subtitles, "Стиль субтитров применён")
    }

    private fun loadExternalSubtitle(uri: Uri) {
        val cachedUri = SubtitleHelper.copySubtitleToCache(this, uri)
        if (cachedUri == null) {
            Toast.makeText(this, R.string.subtitle_load_error, Toast.LENGTH_SHORT).show()
            return
        }
        val ok = mediaPlayer?.addSlave(IMedia.Slave.Type.Subtitle, cachedUri, true) == true
        Toast.makeText(
            this,
            if (ok) R.string.subtitle_loaded else R.string.subtitle_load_error,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun showAudioTracksDialog() {
        val player = mediaPlayer ?: return
        val tracks = player.audioTracks
        if (tracks.isNullOrEmpty()) {
            Toast.makeText(this, R.string.no_audio_tracks, Toast.LENGTH_SHORT).show()
            return
        }
        val currentId = player.audioTrack
        val labels = tracks.map { track ->
            if (track.id == -1) getString(R.string.audio_off)
            else track.name?.takeIf { it.isNotBlank() } ?: "Дорожка #${track.id}"
        }.toTypedArray()
        val checked = tracks.indexOfFirst { it.id == currentId }.coerceAtLeast(0)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.audio_tracks_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                player.setAudioTrack(tracks[which].id)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showSpeedDialog() {
        val speeds = floatArrayOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
        val labels = speeds.map { "${it}x" }.toTypedArray()
        val currentIdx = speeds.indexOfFirst { abs(it - normalPlaybackRate) < 0.05f }.coerceAtLeast(3)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.playback_speed_title)
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                normalPlaybackRate = speeds[which]
                mediaPlayer?.rate = normalPlaybackRate
                binding.btnSpeed.text = "${normalPlaybackRate}x"
                dialog.dismiss()
            }
            .show()
    }

    private fun showSleepTimerDialog() {
        val options = arrayOf(
            getString(R.string.sleep_timer_off),
            "15 мин",
            "30 мин",
            "45 мин",
            "60 мин",
            "90 мин"
        )
        val minutes = intArrayOf(0, 15, 30, 45, 60, 90)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sleep_timer_title)
            .setItems(options) { _, which ->
                sleepTimerRunnable?.let { handler.removeCallbacks(it) }
                sleepTimerRunnable = null
                val mins = minutes[which]
                if (mins > 0) {
                    val task = Runnable {
                        mediaPlayer?.pause()
                        Toast.makeText(this, "Таймер сна: пауза", Toast.LENGTH_LONG).show()
                    }
                    sleepTimerRunnable = task
                    handler.postDelayed(task, mins * 60_000L)
                    Toast.makeText(this, getString(R.string.sleep_timer_set, mins), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, R.string.sleep_timer_off, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            exitReviewAndZoomMode(showNormalControls = false)
            setControlsVisible(false)
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            setControlsVisible(false)
            binding.layoutReviewBar.visibility = View.GONE
            binding.tvZoomStatusBadge.visibility = View.GONE
            binding.zoomMinimap.visibility = View.GONE
            binding.cardScreenshotPreview.visibility = View.GONE
            binding.tvAbLoopBadge.visibility = View.GONE
            binding.btnUnlock.visibility = View.GONE
        } else {
            setupImmersiveSystemUi()
            updateAbLoopBadge()
        }
    }

    private fun saveCurrentProgress() {
        val player = mediaPlayer ?: return
        if (currentUriString.isBlank()) return
        val pos = player.time
        val len = player.length
        prefs.savePosition(currentUriString, pos, len)
        prefs.addToHistory(
            HistoryItem(
                uriString = currentUriString,
                title = currentTitle,
                isOnline = isOnlineStream,
                positionMs = pos.coerceAtLeast(0L),
                durationMs = len.coerceAtLeast(0L),
                timestamp = System.currentTimeMillis(),
                userAgent = currentUserAgent,
                referer = currentReferer
            )
        )
    }

    override fun onPause() {
        super.onPause()
        cancelTvScreensaverTimer()
        if (isScreensaverActive) {
            isScreensaverActive = false
            binding.tvScreensaverView.stop()
        }
        handler.removeCallbacks(clockUpdateRunnable)
        stopFrameAutoRepeat()
        saveCurrentProgress()
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (!inPip && !prefs.backgroundPlay) {
            mediaPlayer?.pause()
        }
    }

    override fun onStop() {
        super.onStop()
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        if (!inPip && !prefs.backgroundPlay) {
            mediaPlayer?.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        abandonPlayerAudioFocus()
        if (noisyReceiverRegistered) {
            runCatching { unregisterReceiver(becomingNoisyReceiver) }
            noisyReceiverRegistered = false
        }
        stopFrameAutoRepeat()
        handler.removeCallbacksAndMessages(null)
        saveCurrentProgress()
        lastPreviewBitmap?.let { if (!it.isRecycled) it.recycle() }
        lastPreviewBitmap = null
        mediaPlayer?.apply {
            stop()
            detachViews()
            release()
        }
        mediaPlayer = null
        libVLC?.release()
        libVLC = null
        closeActivePfd()
        if (prefs.autoClearCache) {
            CacheHelper.clearTemporarySubtitles(applicationContext)
        }
    }

    private fun closeActivePfd() {
        runCatching { activePfd?.close() }
        activePfd = null
    }
}
