package dev.channelcinema.core.streaming

data class CacheEntry(val fileId: Int, val mediaKey: String, val bytes: Long, val lastUsedAt: Long)

/** Decides which streamed partial files to delete (§6.4). Pure so it is unit-testable. */
object CachePolicy {
    enum class Mode { DELETE_ON_STOP, KEEP }

    fun select(
        entries: List<CacheEntry>,
        nowMs: Long,
        config: StreamingConfig,
        mode: Mode = Mode.KEEP,
        maxBytes: Long = config.cacheMaxBytes,
        protectedFileIds: Set<Int> = emptySet(),
    ): List<CacheEntry> {
        val candidates = entries.filter { it.fileId !in protectedFileIds }
        if (mode == Mode.DELETE_ON_STOP) return candidates
        val newestFirst = candidates.sortedByDescending { it.lastUsedAt }
        val toDelete = LinkedHashSet<CacheEntry>()
        newestFirst.forEach { if (nowMs - it.lastUsedAt > config.cacheKeepMs) toDelete += it }
        val kept = newestFirst.filter { it !in toDelete }
        kept.drop(config.cacheMaxItems).forEach { toDelete += it }
        var total = 0L
        for (e in kept.take(config.cacheMaxItems)) {
            total += e.bytes
            if (total > maxBytes) toDelete += e
        }
        return toDelete.toList()
    }
}

/** Disk watchdog thresholds (§6.3); [freeBytes] is injected so tests need no filesystem. */
class DiskGuard(private val config: StreamingConfig = StreamingConfig(), private val freeBytes: () -> Long) {
    @Volatile
    var paused = false
        private set

    fun preflightNeed(length: Long, alreadyDownloaded: Long): Long = (length - alreadyDownloaded).coerceAtLeast(0) + config.diskReservePause

    fun hasSpaceFor(length: Long, alreadyDownloaded: Long): Boolean = freeBytes() >= preflightNeed(length, alreadyDownloaded)

    /** Returns true when the paused state changed. */
    fun check(): Boolean {
        val free = freeBytes()
        val was = paused
        paused = when {
            free < config.diskReservePause -> true
            free > config.diskReserveResume -> false
            else -> paused
        }
        return was != paused
    }
}
