package com.sanxvid.player.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.sanxvid.player.R
import com.sanxvid.player.data.PlayerPreferences
import com.sanxvid.player.databinding.ItemVideoBinding
import com.sanxvid.player.model.FormatUtils
import com.sanxvid.player.model.LocalVideo
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions

class VideoAdapter(
    private val prefs: PlayerPreferences,
    private val onClick: (LocalVideo, Int) -> Unit,
    private val onLongClick: ((LocalVideo) -> Unit)? = null
) : RecyclerView.Adapter<VideoAdapter.VideoViewHolder>() {

    private val items = mutableListOf<LocalVideo>()

    fun submitList(list: List<LocalVideo>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun currentItems(): List<LocalVideo> = items.toList()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoViewHolder {
        val binding = ItemVideoBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VideoViewHolder(binding)
    }

    override fun onBindViewHolder(holder: VideoViewHolder, position: Int) {
        holder.bind(items[position], position)
    }

    override fun getItemCount(): Int = items.size

    inner class VideoViewHolder(
        private val binding: ItemVideoBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(video: LocalVideo, position: Int) {
            val uiScale = prefs.getEffectiveUiScale(binding.root.context).coerceIn(1.0f, 1.45f)
            binding.tvTitle.text = video.title
            binding.tvTitle.textSize = 14f * uiScale
            binding.tvFormatBadge.text = video.extension
            binding.tvDuration.text = FormatUtils.formatDuration(video.durationMs)

            val resPart = if (video.width > 0 && video.height > 0) " • ${video.width}×${video.height}" else ""
            val sizePart = FormatUtils.formatSize(video.sizeBytes)
            binding.tvMeta.text = "${video.folderName} • $sizePart$resPart"
            binding.tvMeta.textSize = 12f * uiScale

            val savedPos = prefs.getPosition(video.uri.toString())
            if (savedPos > 3000L && video.durationMs > 0L) {
                val pct = ((savedPos.toDouble() / video.durationMs.toDouble()) * 100.0).toInt().coerceIn(1, 100)
                binding.pbResume.progress = pct
                binding.pbResume.visibility = View.VISIBLE
            } else {
                binding.pbResume.visibility = View.GONE
            }

            Glide.with(binding.ivThumbnail)
                .load(video.uri)
                .centerCrop()
                .placeholder(R.color.bg_surface)
                .error(R.color.bg_surface)
                .transition(DrawableTransitionOptions.withCrossFade(150))
                .into(binding.ivThumbnail)

            binding.root.isFocusable = true
            binding.root.setOnFocusChangeListener { v, hasFocus ->
                val card = v as? com.google.android.material.card.MaterialCardView ?: return@setOnFocusChangeListener
                val strokeColor = androidx.core.content.ContextCompat.getColor(
                    v.context,
                    if (hasFocus) R.color.accent_cyan else R.color.bg_card_stroke
                )
                card.strokeColor = strokeColor
                card.strokeWidth = ((if (hasFocus) 2.5f else 1f) * v.resources.displayMetrics.density).toInt()
                v.scaleX = if (hasFocus) 1.02f else 1.0f
                v.scaleY = if (hasFocus) 1.02f else 1.0f
            }

            binding.root.setOnClickListener {
                val pos = bindingAdapterPosition
                onClick(video, if (pos >= 0) pos else position)
            }
            binding.root.setOnLongClickListener {
                onLongClick?.invoke(video)
                onLongClick != null
            }
        }
    }
}
