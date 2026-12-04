package dev.channelcinema.core.streaming

import dev.channelcinema.core.model.StreamException

/** Local snapshot of a TDLib file; mirrors the fields of `updateFile.local`. */
data class FileState(
    val localPath: String?,
    val downloadOffset: Long,
    val downloadedPrefixSize: Long,
    val downloadedSize: Long,
    val isActive: Boolean,
    val isCompleted: Boolean,
    val canBeDownloaded: Boolean = true,
)

/**
 * One TDLib file. All calls must be non-blocking except [prefixSize], which is an offline,
 * cheap query that may block briefly and is only called from reader threads.
 */
interface FileUpstream {
    fun state(): FileState
    fun download(offset: Long, limit: Long)
    fun cancel()
    fun prefixSize(offset: Long): Long
    fun setListener(listener: Listener?)

    /** Fallback for an unreadable local path (TDLib `readFilePart`); null when unsupported. */
    fun readPart(offset: Long, count: Int): ByteArray? = null

    interface Listener {
        fun onFileUpdate(state: FileState)
        fun onFailure(error: StreamException)
    }
}
