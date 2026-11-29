package com.sanxvid.player.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sanxvid.player.R
import com.sanxvid.player.data.IptvChannel
import com.sanxvid.player.data.M3uParser
import com.sanxvid.player.data.PlayerPreferences
import com.sanxvid.player.databinding.ActivityIptvBinding
import com.sanxvid.player.databinding.ItemIptvChannelBinding
import com.sanxvid.player.model.FormatUtils
import com.sanxvid.player.player.PlayerActivity
import com.bumptech.glide.Glide
import com.google.android.material.chip.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class IptvActivity : AppCompatActivity() {

    private lateinit var binding: ActivityIptvBinding
    private lateinit var prefs: PlayerPreferences
    private lateinit var adapter: ChannelAdapter

    private var allChannels: List<IptvChannel> = emptyList()
    private var selectedGroup: String? = null
    private var query: String = ""

    private val pickM3uLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            loadChannelsFromLocalUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityIptvBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PlayerPreferences(this)
        binding.toolbarIptv.setNavigationOnClickListener { finish() }

        adapter = ChannelAdapter { _, index ->
            val shown = adapter.currentItems()
            val uris = ArrayList(shown.map { it.url })
            val titles = ArrayList(shown.map { it.title })
            startActivity(
                PlayerActivity.createIntent(
                    context = this,
                    uriString = uris[index],
                    title = titles[index],
                    cacheMs = prefs.networkCachingMs,
                    playlistUris = uris,
                    playlistTitles = titles,
                    playlistIndex = index
                )
            )
        }
        binding.rvChannels.layoutManager = LinearLayoutManager(this)
        binding.rvChannels.adapter = adapter

        if (prefs.lastIptvUrl.isNotBlank()) {
            binding.etM3uUrl.setText(prefs.lastIptvUrl)
        }

        binding.btnLoadM3uUrl.setOnClickListener {
            val raw = binding.etM3uUrl.text?.toString().orEmpty().trim()
            val url = FormatUtils.extractUrlFromText(raw) ?: raw
            if (!FormatUtils.isNetworkUrl(url)) {
                Toast.makeText(this, R.string.invalid_url, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.lastIptvUrl = url
            loadChannelsFromUrl(url)
        }

        binding.btnPickM3uFile.setOnClickListener {
            pickM3uLauncher.launch(arrayOf("*/*"))
        }

        binding.etChannelSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty().trim()
                applyFilter()
            }
        })
    }

    private fun loadChannelsFromUrl(url: String) {
        binding.pbIptvLoading.visibility = View.VISIBLE
        binding.tvIptvEmpty.visibility = View.GONE
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { M3uParser.loadFromUrl(url, prefs.defaultUserAgent) }
            }
            binding.pbIptvLoading.visibility = View.GONE
            result.onSuccess { channels ->
                onChannelsLoaded(channels)
            }.onFailure { err ->
                binding.tvIptvEmpty.visibility = View.VISIBLE
                Toast.makeText(
                    this@IptvActivity,
                    "Ошибка загрузки плейлиста: ${err.localizedMessage ?: "проверьте ссылку"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun loadChannelsFromLocalUri(uri: android.net.Uri) {
        binding.pbIptvLoading.visibility = View.VISIBLE
        binding.tvIptvEmpty.visibility = View.GONE
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { M3uParser.loadFromUri(this@IptvActivity, uri) }
            }
            binding.pbIptvLoading.visibility = View.GONE
            result.onSuccess { channels ->
                onChannelsLoaded(channels)
            }.onFailure { err ->
                binding.tvIptvEmpty.visibility = View.VISIBLE
                Toast.makeText(
                    this@IptvActivity,
                    "Не удалось прочитать файл: ${err.localizedMessage}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun onChannelsLoaded(channels: List<IptvChannel>) {
        allChannels = channels
        selectedGroup = null
        if (channels.isEmpty()) {
            binding.layoutChannelSearch.visibility = View.GONE
            binding.scrollGroups.visibility = View.GONE
            binding.tvIptvEmpty.visibility = View.VISIBLE
            Toast.makeText(this, "В плейлисте не найдено каналов", Toast.LENGTH_SHORT).show()
            adapter.submitList(emptyList())
            return
        }
        binding.layoutChannelSearch.visibility = View.VISIBLE
        binding.scrollGroups.visibility = View.VISIBLE
        binding.tvIptvEmpty.visibility = View.GONE
        rebuildGroupChips()
        applyFilter()
        Toast.makeText(this, "Загружено каналов: ${channels.size}", Toast.LENGTH_SHORT).show()
    }

    private fun rebuildGroupChips() {
        binding.chipGroupCategories.removeAllViews()
        val groups = allChannels.map { it.group }.distinct().sorted()

        val allChip = Chip(this).apply {
            id = View.generateViewId()
            text = "Все (${allChannels.size})"
            isCheckable = true
            isChecked = selectedGroup == null
            setOnClickListener {
                selectedGroup = null
                applyFilter()
            }
        }
        binding.chipGroupCategories.addView(allChip)

        for (group in groups) {
            val count = allChannels.count { it.group == group }
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = "$group ($count)"
                isCheckable = true
                isChecked = selectedGroup == group
                setOnClickListener {
                    selectedGroup = group
                    applyFilter()
                }
            }
            binding.chipGroupCategories.addView(chip)
        }
    }

    private fun applyFilter() {
        val q = query.lowercase(Locale.getDefault())
        val filtered = allChannels.filter { ch ->
            val matchGroup = selectedGroup == null || ch.group == selectedGroup
            val matchQuery = q.isBlank() ||
                ch.title.lowercase(Locale.getDefault()).contains(q) ||
                ch.group.lowercase(Locale.getDefault()).contains(q)
            matchGroup && matchQuery
        }
        adapter.submitList(filtered)
        binding.tvIptvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private class ChannelAdapter(
        private val onClick: (IptvChannel, Int) -> Unit
    ) : RecyclerView.Adapter<ChannelAdapter.VH>() {

        private val items = mutableListOf<IptvChannel>()

        fun submitList(list: List<IptvChannel>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        fun currentItems(): List<IptvChannel> = items.toList()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemIptvChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position], position)
        }

        override fun getItemCount(): Int = items.size

        inner class VH(private val b: ItemIptvChannelBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(ch: IptvChannel, pos: Int) {
                b.tvChannelTitle.text = ch.title
                b.tvChannelGroup.text = ch.group
                if (ch.logoUrl.isNotBlank()) {
                    Glide.with(b.ivChannelLogo)
                        .load(ch.logoUrl)
                        .placeholder(R.drawable.ic_tv)
                        .error(R.drawable.ic_tv)
                        .into(b.ivChannelLogo)
                } else {
                    b.ivChannelLogo.setImageResource(R.drawable.ic_tv)
                }
                b.root.setOnClickListener { onClick(ch, pos) }
            }
        }
    }
}
