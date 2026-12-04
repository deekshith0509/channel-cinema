package dev.channelcinema.core.model

data class ItemKey(val accountId: Long, val chatId: Long, val messageId: Long)

enum class VideoKind { NATIVE, DOCUMENT, PAID }

enum class Confidence { HIGH, LOW }

data class VideoItem(
    val accountId: Long,
    val chatId: Long,
    val messageId: Long,
    val topicId: Long = 0,
    val mediaKey: String,
    val fileIdCache: Int = 0,
    val kind: VideoKind,
    val confidence: Confidence = Confidence.HIGH,
    val title: String,
    val caption: String = "",
    val fileName: String = "",
    val mimeType: String = "",
    val ext: String = "",
    val sizeBytes: Long = 0,
    val durationSec: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val supportsStreaming: Boolean = false,
    val date: Long = 0,
    val editDate: Long = 0,
    val albumId: Long = 0,
    val thumbUniqueId: String? = null,
    val thumbFileIdCache: Int = 0,
    val minithumb: ByteArray? = null,
    val hasSpoiler: Boolean = false,
    val isProtected: Boolean = false,
    val startTimestamp: Int = 0,
    val hasAlternatives: Boolean = false,
    val hasStoryboard: Boolean = false,
    val deleted: Boolean = false,
    val mediaReplacedAt: Long = 0,
    val seriesId: Long? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val part: Int? = null,
    val seriesUserOverride: Boolean = false,
) {
    val key: ItemKey get() = ItemKey(accountId, chatId, messageId)

    override fun equals(other: Any?): Boolean = other is VideoItem && key == other.key && mediaKey == other.mediaKey &&
        title == other.title && editDate == other.editDate && deleted == other.deleted && isProtected == other.isProtected

    override fun hashCode(): Int = key.hashCode() * 31 + mediaKey.hashCode()
}

enum class SourceType { CHANNEL, GROUP, PRIVATE, SAVED, TOPIC }

enum class AccessState { OK, LOST }

data class Source(
    val accountId: Long,
    val chatId: Long,
    val topicId: Long = 0,
    val type: SourceType,
    val title: String,
    val username: String? = null,
    val photoUniqueId: String? = null,
    val isFavorite: Boolean = false,
    val hidden: Boolean = false,
    val accessState: AccessState = AccessState.OK,
    val defaultPlayerId: String? = null,
    val addedAt: Long = 0,
    val lastOpenedAt: Long = 0,
)

enum class WatchSource { IN_APP, EXTERNAL_RESULT, MANUAL }

data class WatchState(
    val accountId: Long,
    val chatId: Long,
    val messageId: Long,
    val mediaKey: String,
    val positionMs: Long = 0,
    val durationMs: Long? = null,
    val completed: Boolean = false,
    val source: WatchSource = WatchSource.IN_APP,
    val playerId: String? = null,
    val updatedAt: Long = 0,
    val lastPlayedAt: Long = 0,
) {
    val progress: Float
        get() = durationMs?.takeIf { it > 0 }?.let { (positionMs.toFloat() / it).coerceIn(0f, 1f) } ?: 0f
}

data class Bookmark(
    val id: Long = 0,
    val accountId: Long,
    val chatId: Long,
    val messageId: Long,
    val mediaKey: String,
    val positionMs: Long,
    val label: String = "",
    val createdAt: Long = 0,
    val stale: Boolean = false,
)

enum class ListKind { WATCH_LATER, CUSTOM }

data class VideoList(val id: Long = 0, val accountId: Long, val name: String, val kind: ListKind, val createdAt: Long = 0, val updatedAt: Long = 0)

data class DownloadItem(
    val accountId: Long,
    val chatId: Long,
    val messageId: Long,
    val fileId: Int,
    val mediaKey: String,
    val state: DownloadState,
    val bytes: Long,
    val total: Long,
    val error: String? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

enum class DownloadState { QUEUED, RUNNING, PAUSED, DONE, FAILED }

data class SeriesInfo(val name: String, val normalizedName: String, val season: Int?, val episode: Int?, val part: Int?)
