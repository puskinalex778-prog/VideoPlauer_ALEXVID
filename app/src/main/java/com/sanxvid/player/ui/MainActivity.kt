package com.sanxvid.player.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.sanxvid.player.R
import com.sanxvid.player.data.PlayerPreferences
import com.sanxvid.player.data.VideoScanner
import com.sanxvid.player.databinding.ActivityMainBinding
import com.sanxvid.player.model.FormatUtils
import com.sanxvid.player.model.LocalVideo
import com.sanxvid.player.model.SortOrder
import com.sanxvid.player.player.PlayerActivity
import com.sanxvid.player.player.TvScreensaverView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PlayerPreferences

    private lateinit var videoAdapter: VideoAdapter
    private lateinit var streamAdapter: StreamAdapter
    private lateinit var historyAdapter: HistoryAdapter

    private var allVideos: List<LocalVideo> = emptyList()
    private var selectedFolder: String? = null
    private var searchQuery: String = ""
    private var advancedExpanded = false

    private val screensaverHandler = Handler(Looper.getMainLooper())
    private var isScreensaverActive = false
    private val screensaverRunnable = Runnable { showTvScreensaver() }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            binding.cardPermission.visibility = View.GONE
        } else {
            binding.cardPermission.visibility = View.VISIBLE
        }
        loadVideos()
    }

    private val pickGalleryVideosLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(30)
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        importUrisIntoLibrary(uris, "Из галереи")
    }

    private val importFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        importUrisIntoLibrary(uris, "Из галереи")
    }

    private fun importUrisIntoLibrary(uris: List<android.net.Uri>, folderLabel: String) {
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    runCatching {
                        contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    VideoScanner.extractVideoMetadata(this@MainActivity, uri, folderLabel)
                }
            }
            prefs.addGalleryVideos(imported)
            selectedFolder = folderLabel
            loadVideos()
            val msg = if (imported.size == 1) {
                "Видео добавлено в библиотеку"
            } else {
                "Добавлено видео: ${imported.size}"
            }
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val title = VideoScanner.resolveDisplayName(this, uri)
            startActivity(
                PlayerActivity.createIntent(
                    context = this,
                    uriString = uri.toString(),
                    title = title
                )
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PlayerPreferences(this)

        setupToolbar()
        setupBottomNav()
        setupVideosTab()
        setupOnlineTab()
        setupHistoryTab()

        checkPermissionAndLoad()
    }

    override fun onResume() {
        super.onResume()
        refreshHistory()
        refreshContinueBanner()
        val cacheStep = ((prefs.networkCachingMs - 500) / 500).coerceIn(0, 10)
        binding.seekNetworkCache.progress = cacheStep
        binding.tvCacheValue.text = "${getString(R.string.network_cache_label)}: ${prefs.networkCachingMs} мс"
        if (hasVideoPermission() && allVideos.isNotEmpty()) {
            videoAdapter.notifyDataSetChanged()
        }
        scheduleTvScreensaver()
    }

    override fun onPause() {
        super.onPause()
        screensaverHandler.removeCallbacks(screensaverRunnable)
        if (isScreensaverActive) {
            isScreensaverActive = false
            binding.tvScreensaverView.stop()
        }
    }

    private fun scheduleTvScreensaver() {
        screensaverHandler.removeCallbacks(screensaverRunnable)
        if (!prefs.isTvModeEffective(this) || isScreensaverActive) return
        val mins = prefs.screensaverTimeoutMinutes
        if (mins <= 0) return
        screensaverHandler.postDelayed(screensaverRunnable, mins * 60_000L)
    }

    private fun showTvScreensaver() {
        if (!prefs.isTvModeEffective(this) || isFinishing || isDestroyed) return
        isScreensaverActive = true
        val modeIdx = prefs.pickNextScreensaverIndex()
        val mode = when (modeIdx) {
            0 -> TvScreensaverView.Mode.FISH
            1 -> TvScreensaverView.Mode.BROKEN_ROACH
            2 -> TvScreensaverView.Mode.CINEMA
            3 -> TvScreensaverView.Mode.MATRIX
            else -> TvScreensaverView.Mode.COSMOS_NEON
        }
        val snapshot = if (mode == TvScreensaverView.Mode.CINEMA && binding.root.width > 0 && binding.root.height > 0) {
            runCatching {
                val bmp = android.graphics.Bitmap.createBitmap(
                    binding.root.width,
                    binding.root.height,
                    android.graphics.Bitmap.Config.ARGB_8888
                )
                val canvas = android.graphics.Canvas(bmp)
                binding.root.draw(canvas)
                bmp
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isScreensaverActive) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                dismissTvScreensaver()
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            scheduleTvScreensaver()
        }
        return super.dispatchKeyEvent(event)
    }

    private fun refreshContinueBanner() {
        val last = prefs.getHistory().firstOrNull()
        if (last == null) {
            binding.cardContinueWatching.visibility = View.GONE
            return
        }
        binding.cardContinueWatching.visibility = View.VISIBLE
        binding.tvContinueTitle.text = last.title
        val typeTag = if (last.isOnline) "Онлайн" else "Видео"
        val posPart = if (last.durationMs > 0L) {
            "${FormatUtils.formatDuration(last.positionMs)} / ${FormatUtils.formatDuration(last.durationMs)}"
        } else if (last.positionMs > 0L) {
            FormatUtils.formatDuration(last.positionMs)
        } else {
            "Открыть снова"
        }
        binding.tvContinueTime.text = "$typeTag • $posPart"
        binding.cardContinueWatching.setOnClickListener {
            startActivity(
                PlayerActivity.createIntent(
                    context = this,
                    uriString = last.uriString,
                    title = last.title,
                    userAgent = last.userAgent,
                    referer = last.referer,
                    cacheMs = prefs.networkCachingMs
                )
            )
        }
    }

    private fun setupToolbar() {
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_sort -> {
                    showSortDialog()
                    true
                }

                R.id.action_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java))
                    true
                }

                else -> false
            }
        }
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_videos -> {
                    binding.tabVideos.visibility = View.VISIBLE
                    binding.tabOnline.visibility = View.GONE
                    binding.tabHistory.visibility = View.GONE
                    binding.fabOpenFile.show()
                    true
                }

                R.id.nav_online -> {
                    binding.tabVideos.visibility = View.GONE
                    binding.tabOnline.visibility = View.VISIBLE
                    binding.tabHistory.visibility = View.GONE
                    binding.fabOpenFile.hide()
                    refreshStreams()
                    true
                }

                R.id.nav_history -> {
                    binding.tabVideos.visibility = View.GONE
                    binding.tabOnline.visibility = View.GONE
                    binding.tabHistory.visibility = View.VISIBLE
                    binding.fabOpenFile.hide()
                    refreshHistory()
                    true
                }

                else -> false
            }
        }
    }

    // --- TAB 1: LOCAL VIDEOS ---

    private fun setupVideosTab() {
        videoAdapter = VideoAdapter(
            prefs = prefs,
            onClick = { video, index ->
                try {
                    val currentList = videoAdapter.currentItems()
                    val safeIndex = if (index in currentList.indices && currentList[index].uri == video.uri) {
                        index
                    } else {
                        currentList.indexOfFirst { it.uri == video.uri }.coerceAtLeast(0)
                    }
                    val uris = ArrayList<String>(currentList.size)
                    val titles = ArrayList<String>(currentList.size)
                    for (item in currentList) {
                        uris.add(item.uri.toString())
                        titles.add(item.title)
                    }
                    val intent = if (uris.isNotEmpty() && safeIndex in uris.indices) {
                        PlayerActivity.createIntent(
                            context = this,
                            uriString = uris[safeIndex],
                            title = titles[safeIndex],
                            playlistUris = uris,
                            playlistTitles = titles,
                            playlistIndex = safeIndex
                        )
                    } else {
                        PlayerActivity.createIntent(
                            context = this,
                            uriString = video.uri.toString(),
                            title = video.title
                        )
                    }
                    startActivity(intent)
                } catch (t: Throwable) {
                    Toast.makeText(
                        this,
                        "Ошибка открытия видео: ${t.javaClass.simpleName}: ${t.localizedMessage ?: ""}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            },
            onLongClick = { video ->
                if (video.folderName == "Из галереи") {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(video.title)
                        .setMessage("Убрать это видео из списка «Из галереи» в SANXVID? (Файл в галерее телефона не удалится)")
                        .setPositiveButton("Убрать") { _, _ ->
                            prefs.removeGalleryVideo(video.uri.toString())
                            loadVideos()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
        )
        binding.rvVideos.layoutManager = LinearLayoutManager(this)
        binding.rvVideos.adapter = videoAdapter

        binding.swipeRefresh.setColorSchemeResources(R.color.accent_cyan, R.color.accent_violet)
        binding.swipeRefresh.setOnRefreshListener { loadVideos() }

        binding.btnGrantPermission.setOnClickListener { requestVideoPermission() }
        binding.btnPickFromGalleryCard.setOnClickListener { openGalleryPicker() }
        binding.btnQuickGallery.setOnClickListener { openGalleryPicker() }

        binding.fabOpenFile.setOnClickListener {
            showAddVideoMenu()
        }

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString().orEmpty().trim()
                applyVideoFilterAndSort()
            }
        })
    }

    private fun requiredVideoPermission(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    private fun hasVideoPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            requiredVideoPermission()
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestVideoPermission() {
        permissionLauncher.launch(requiredVideoPermission())
    }

    private fun openGalleryPicker() {
        pickGalleryVideosLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
        )
    }

    private fun showAddVideoMenu() {
        val options = arrayOf(
            "Добавить видео из Галереи (одно или несколько)",
            "Импортировать файлы в библиотеку (MKV, AVI, TS, FLV…)",
            "Открыть любой файл сразу без добавления"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.add_video)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openGalleryPicker()
                    1 -> importFilesLauncher.launch(arrayOf("video/*", "*/*"))
                    2 -> openDocumentLauncher.launch(arrayOf("video/*", "*/*"))
                }
            }
            .show()
    }

    private fun checkPermissionAndLoad() {
        if (hasVideoPermission()) {
            binding.cardPermission.visibility = View.GONE
            loadVideos()
        } else {
            binding.cardPermission.visibility = View.VISIBLE
            loadVideos()
            requestVideoPermission()
        }
    }

    private fun loadVideos() {
        val hasPerm = hasVideoPermission()
        binding.cardPermission.visibility = if (hasPerm) View.GONE else View.VISIBLE
        binding.swipeRefresh.isRefreshing = true
        lifecycleScope.launch {
            val combined = withContext(Dispatchers.IO) {
                val galleryList = prefs.getGalleryVideos()
                val deviceList = if (hasPerm) VideoScanner.scanDeviceVideos(this@MainActivity) else emptyList()
                val existingUris = galleryList.map { it.uri.toString() }.toHashSet()
                galleryList + deviceList.filterNot { it.uri.toString() in existingUris }
            }
            allVideos = combined
            if (selectedFolder != null && allVideos.none { it.folderName == selectedFolder }) {
                selectedFolder = null
            }
            rebuildFolderChips()
            applyVideoFilterAndSort()
            binding.swipeRefresh.isRefreshing = false
        }
    }

    private fun rebuildFolderChips() {
        binding.chipGroupFolders.removeAllViews()
        val folders = allVideos.map { it.folderName }.distinct().sorted()

        val allChip = Chip(this).apply {
            id = View.generateViewId()
            text = "${getString(R.string.all_folders)} (${allVideos.size})"
            isCheckable = true
            isChecked = selectedFolder == null
            setOnClickListener {
                selectedFolder = null
                applyVideoFilterAndSort()
            }
        }
        binding.chipGroupFolders.addView(allChip)

        for (folder in folders) {
            val count = allVideos.count { it.folderName == folder }
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = "$folder ($count)"
                isCheckable = true
                isChecked = selectedFolder == folder
                setOnClickListener {
                    selectedFolder = folder
                    applyVideoFilterAndSort()
                }
            }
            binding.chipGroupFolders.addView(chip)
        }
    }

    private fun applyVideoFilterAndSort() {
        val q = searchQuery.lowercase(Locale.getDefault())
        val filtered = allVideos.filter { video ->
            val matchFolder = selectedFolder == null || video.folderName == selectedFolder
            val matchQuery = q.isBlank() ||
                video.title.lowercase(Locale.getDefault()).contains(q) ||
                video.displayName.lowercase(Locale.getDefault()).contains(q)
            matchFolder && matchQuery
        }

        val sorted = when (prefs.sortOrder) {
            SortOrder.DATE_DESC -> filtered.sortedByDescending { it.dateAdded }
            SortOrder.NAME_ASC -> filtered.sortedBy { it.title.lowercase(Locale.getDefault()) }
            SortOrder.SIZE_DESC -> filtered.sortedByDescending { it.sizeBytes }
            SortOrder.DURATION_DESC -> filtered.sortedByDescending { it.durationMs }
        }

        videoAdapter.submitList(sorted)
        binding.tvEmptyVideos.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
    }

    // --- TAB 2: ONLINE STREAMING ---

    private fun setupOnlineTab() {
        streamAdapter = StreamAdapter(
            onPlay = { stream ->
                startActivity(
                    PlayerActivity.createIntent(
                        context = this,
                        uriString = stream.url,
                        title = stream.title,
                        userAgent = stream.userAgent,
                        referer = stream.referer,
                        cacheMs = prefs.networkCachingMs
                    )
                )
            },
            onDelete = { stream ->
                prefs.deleteStream(stream.id)
                refreshStreams()
            }
        )
        binding.rvStreams.layoutManager = LinearLayoutManager(this)
        binding.rvStreams.adapter = streamAdapter

        // Network cache seekbar (500ms .. 5500ms in 500ms steps)
        val initialStep = ((prefs.networkCachingMs - 500) / 500).coerceIn(0, 10)
        binding.seekNetworkCache.progress = initialStep
        binding.tvCacheValue.text = "${getString(R.string.network_cache_label)}: ${prefs.networkCachingMs} мс"

        binding.seekNetworkCache.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                val ms = 500 + progress * 500
                prefs.networkCachingMs = ms
                binding.tvCacheValue.text = "${getString(R.string.network_cache_label)}: $ms мс"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })

        binding.tvToggleAdvanced.setOnClickListener {
            advancedExpanded = !advancedExpanded
            binding.layoutAdvancedStream.visibility = if (advancedExpanded) View.VISIBLE else View.GONE
            binding.tvToggleAdvanced.text = if (advancedExpanded) {
                "▾ ${getString(R.string.advanced_options)}"
            } else {
                "▸ ${getString(R.string.advanced_options)}"
            }
        }

        binding.btnPasteUrl.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            val extracted = FormatUtils.extractUrlFromText(clipText) ?: clipText.trim()
            if (extracted.isBlank()) {
                Toast.makeText(this, R.string.clipboard_empty, Toast.LENGTH_SHORT).show()
            } else {
                binding.etStreamUrl.setText(extracted)
            }
        }

        binding.btnPasteAndPlay.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            val extracted = FormatUtils.extractUrlFromText(clipText) ?: clipText.trim()
            if (!FormatUtils.isNetworkUrl(extracted)) {
                Toast.makeText(this, R.string.invalid_url, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            binding.etStreamUrl.setText(extracted)
            startActivity(
                PlayerActivity.createIntent(
                    context = this,
                    uriString = extracted,
                    title = binding.etStreamName.text?.toString().orEmpty().trim(),
                    userAgent = binding.etUserAgent.text?.toString().orEmpty().trim(),
                    referer = binding.etReferer.text?.toString().orEmpty().trim(),
                    cacheMs = prefs.networkCachingMs
                )
            )
        }

        binding.btnPlayStream.setOnClickListener {
            val rawUrl = binding.etStreamUrl.text?.toString().orEmpty().trim()
            val cleanUrl = FormatUtils.extractUrlFromText(rawUrl) ?: rawUrl
            if (!FormatUtils.isNetworkUrl(cleanUrl)) {
                Toast.makeText(this, R.string.invalid_url, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val title = binding.etStreamName.text?.toString().orEmpty().trim()
            val ua = binding.etUserAgent.text?.toString().orEmpty().trim()
            val ref = binding.etReferer.text?.toString().orEmpty().trim()

            startActivity(
                PlayerActivity.createIntent(
                    context = this,
                    uriString = cleanUrl,
                    title = title,
                    userAgent = ua,
                    referer = ref,
                    cacheMs = prefs.networkCachingMs
                )
            )
        }

        binding.btnSaveStream.setOnClickListener {
            val rawUrl = binding.etStreamUrl.text?.toString().orEmpty().trim()
            val cleanUrl = FormatUtils.extractUrlFromText(rawUrl) ?: rawUrl
            if (!FormatUtils.isNetworkUrl(cleanUrl)) {
                Toast.makeText(this, R.string.invalid_url, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val title = binding.etStreamName.text?.toString().orEmpty().trim()
            val ua = binding.etUserAgent.text?.toString().orEmpty().trim()
            val ref = binding.etReferer.text?.toString().orEmpty().trim()
            prefs.saveStream(title, cleanUrl, ua, ref)
            refreshStreams()
            Toast.makeText(this, R.string.stream_saved, Toast.LENGTH_SHORT).show()
        }

        binding.cardOpenIptv.setOnClickListener {
            startActivity(Intent(this, IptvActivity::class.java))
        }

        refreshStreams()
    }

    private fun refreshStreams() {
        streamAdapter.submitList(prefs.getStreams())
    }

    // --- TAB 3: HISTORY ---

    private fun setupHistoryTab() {
        historyAdapter = HistoryAdapter { item ->
            startActivity(
                PlayerActivity.createIntent(
                    context = this,
                    uriString = item.uriString,
                    title = item.title,
                    userAgent = item.userAgent,
                    referer = item.referer,
                    cacheMs = prefs.networkCachingMs
                )
            )
        }
        binding.rvHistory.layoutManager = LinearLayoutManager(this)
        binding.rvHistory.adapter = historyAdapter

        binding.btnClearHistory.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clear_history)
                .setMessage(R.string.clear_history_confirm)
                .setPositiveButton(R.string.clear_history) { _, _ ->
                    prefs.clearHistory()
                    refreshHistory()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        refreshHistory()
    }

    private fun refreshHistory() {
        val list = prefs.getHistory()
        historyAdapter.submitList(list)
        binding.tvEmptyHistory.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        binding.btnClearHistory.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    // --- DIALOGS ---

    private fun showSortDialog() {
        val options = arrayOf(
            getString(R.string.sort_date_desc),
            getString(R.string.sort_name_asc),
            getString(R.string.sort_size_desc),
            getString(R.string.sort_duration_desc)
        )
        val orders = SortOrder.entries
        val currentIdx = orders.indexOf(prefs.sortOrder).coerceAtLeast(0)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sort_title)
            .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                prefs.sortOrder = orders[which]
                applyVideoFilterAndSort()
                dialog.dismiss()
            }
            .show()
    }
}
