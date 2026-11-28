package com.alexvid.player.data

import android.content.Context
import android.net.Uri
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class IptvChannel(
    val title: String,
    val url: String,
    val group: String = "Общие",
    val logoUrl: String = ""
)

object M3uParser {

    private val groupRegex = Regex("""group-title="([^"]*)"""", RegexOption.IGNORE_CASE)
    private val logoRegex = Regex("""tvg-logo="([^"]*)"""", RegexOption.IGNORE_CASE)

    fun loadFromUrl(playlistUrl: String, userAgent: String = ""): List<IptvChannel> {
        val conn = (URL(playlistUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty(
                "User-Agent",
                userAgent.ifBlank { "ALEXVID/2.0 (Android; IPTV)" }
            )
        }
        return try {
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                parseLines(reader.readLines())
            }
        } finally {
            conn.disconnect()
        }
    }

    fun loadFromUri(context: Context, uri: Uri): List<IptvChannel> {
        return context.contentResolver.openInputStream(uri)?.use { input ->
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
                parseLines(reader.readLines())
            }
        } ?: emptyList()
    }

    fun parseLines(lines: List<String>): List<IptvChannel> {
        val channels = mutableListOf<IptvChannel>()
        var pendingTitle = ""
        var pendingGroup = "Общие"
        var pendingLogo = ""

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingGroup = groupRegex.find(line)?.groupValues?.getOrNull(1)
                    ?.trim()?.ifBlank { "Общие" } ?: "Общие"
                pendingLogo = logoRegex.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                val commaIdx = line.lastIndexOf(',')
                pendingTitle = if (commaIdx >= 0 && commaIdx + 1 < line.length) {
                    line.substring(commaIdx + 1).trim()
                } else {
                    "Канал ${channels.size + 1}"
                }
            } else if (!line.startsWith("#")) {
                if (line.startsWith("http://", true) ||
                    line.startsWith("https://", true) ||
                    line.startsWith("rtsp://", true) ||
                    line.startsWith("rtmp://", true) ||
                    line.startsWith("udp://", true) ||
                    line.startsWith("mms://", true)
                ) {
                    val title = pendingTitle.ifBlank {
                        line.substringAfterLast('/').substringBefore('?').ifBlank { "Канал ${channels.size + 1}" }
                    }
                    channels.add(
                        IptvChannel(
                            title = title,
                            url = line,
                            group = pendingGroup,
                            logoUrl = pendingLogo
                        )
                    )
                }
                pendingTitle = ""
                pendingGroup = "Общие"
                pendingLogo = ""
            }
        }
        return channels
    }
}
