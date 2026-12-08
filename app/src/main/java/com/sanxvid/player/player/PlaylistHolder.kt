package com.sanxvid.player.player

/**
 * In-memory holder for active video / IPTV playlists.
 * Prevents Android Binder IPC TransactionTooLargeException (> 1 MB Intent limit)
 * when opening a video from a large library (e.g. 4,000+ videos) or large IPTV M3U list.
 */
object PlaylistHolder {
    @Volatile
    var uris: List<String> = emptyList()
        private set

    @Volatile
    var titles: List<String> = emptyList()
        private set

    @Volatile
    var startIndex: Int = 0
        private set

    fun set(uris: List<String>, titles: List<String>, startIndex: Int) {
        this.uris = uris
        this.titles = titles
        this.startIndex = startIndex.coerceIn(0, (uris.size - 1).coerceAtLeast(0))
    }

    fun clear() {
        uris = emptyList()
        titles = emptyList()
        startIndex = 0
    }
}
