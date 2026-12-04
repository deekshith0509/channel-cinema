package dev.channelcinema.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey
import dev.channelcinema.core.model.AccessState
import dev.channelcinema.core.model.Confidence
import dev.channelcinema.core.model.DownloadState
import dev.channelcinema.core.model.ListKind
import dev.channelcinema.core.model.SourceType
import dev.channelcinema.core.model.VideoKind
import dev.channelcinema.core.model.WatchSource

@Entity(tableName = "account")
data class AccountEntity(
    @PrimaryKey val accountId: Long,
    val slot: String,
    val displayName: String,
    val username: String?,
    val addedAt: Long,
    val lastActiveAt: Long,
)

@Entity(tableName = "source", primaryKeys = ["accountId", "chatId", "topicId"])
data class SourceEntity(
    val accountId: Long,
    val chatId: Long,
    val topicId: Long,
    val type: SourceType,
    val title: String,
    val username: String?,
    val photoUniqueId: String?,
    val isFavorite: Boolean,
    val hidden: Boolean,
    val accessState: AccessState,
    val defaultPlayerId: String?,
    val addedAt: Long,
    val lastOpenedAt: Long,
)

@Entity(tableName = "source_index", primaryKeys = ["accountId", "chatId", "topicId"])
data class SourceIndexEntity(
    val accountId: Long,
    val chatId: Long,
    val topicId: Long,
    val newestMessageId: Long = 0,
    val oldestVideoCursor: Long = 0,
    val oldestDocCursor: Long = 0,
    val videoComplete: Boolean = false,
    val docComplete: Boolean = false,
    val approxVideoCount: Int = 0,
    val approxDocCount: Int = 0,
    val countsAt: Long = 0,
    val lastReconcileAt: Long = 0,
)

@Entity(
    tableName = "video",
    primaryKeys = ["accountId", "chatId", "messageId"],
    indices = [
        Index(value = ["accountId", "chatId", "topicId", "date"]),
        Index(value = ["accountId", "date"]),
        Index(value = ["accountId", "seriesId"]),
        Index(value = ["accountId", "mediaKey"]),
    ],
)
data class VideoEntity(
    val accountId: Long,
    val chatId: Long,
    val messageId: Long,
    val topicId: Long,
    val mediaKey: String,
    val fileIdCache: Int,
    val kind: VideoKind,
    val confidence: Confidence,
    val title: String,
    val caption: String,
    val fileName: String,
    val mimeType: String,
    val ext: String,
    val sizeBytes: Long,
    val durationSec: Int?,
    val width: Int?,
    val height: Int?,
    val supportsStreaming: Boolean,
    val date: Long,
    val editDate: Long,
    val albumId: Long,
    val thumbUniqueId: String?,
    val thumbFileIdCache: Int,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val minithumb: ByteArray?,
    val hasSpoiler: Boolean,
    val isProtected: Boolean,
    val startTimestamp: Int,
    val hasAlternatives: Boolean,
    val hasStoryboard: Boolean,
    val deleted: Boolean,
    val mediaReplacedAt: Long,
    val seriesId: Long?,
    val season: Int?,
    val episode: Int?,
    val part: Int?,
    val seriesUserOverride: Boolean,
)

@Fts4(contentEntity = VideoEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61, tokenizerArgs = ["remove_diacritics=1"])
@Entity(tableName = "video_fts")
data class VideoFts(val title: String, val caption: String, val fileName: String)

@Entity(tableName = "series", primaryKeys = ["accountId", "seriesId"])
data class SeriesEntity(
    val accountId: Long,
    val seriesId: Long,
    val chatId: Long,
    val topicId: Long,
    val name: String,
    val normalizedName: String,
    val userCreated: Boolean,
)

@Entity(tableName = "watch_state", primaryKeys = ["accountId", "chatId", "messageId"])
data class WatchStateEntity(
    val accountId: Long,
    val chatId: Long,
    val messageId: Long,
    val mediaKey: String,
    val positionMs: Long,
    val durationMs: Long?,
    val completed: Boolean,
    val source: WatchSource,
    val playerId: String?,
    val updatedAt: Long,
    val lastPlayedAt: Long,
)

@Entity(tableName = "bookmark", indices = [Index(value = ["accountId", "chatId", "messageId"])])
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val chatId: Long,
    val messageId: Long,
    val mediaKey: String,
    val positionMs: Long,
    val label: String,
    val createdAt: Long,
    val stale: Boolean,
)

@Entity(tableName = "list", indices = [Index(value = ["accountId"])])
data class ListEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val name: String,
    val kind: ListKind,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(tableName = "list_item", primaryKeys = ["listId", "chatId", "messageId"])
data class ListItemEntity(
    val listId: Long,
    val chatId: Long,
    val messageId: Long,
    val accountId: Long,
    val position: Int,
    val addedAt: Long,
)

@Entity(tableName = "queue_item", primaryKeys = ["accountId", "position"])
data class QueueItemEntity(val accountId: Long, val position: Int, val chatId: Long, val messageId: Long)

@Entity(tableName = "download", primaryKeys = ["accountId", "chatId", "messageId"])
data class DownloadEntity(
    val accountId: Long,
    val chatId: Long,
    val messageId: Long,
    val fileId: Int,
    val mediaKey: String,
    val state: DownloadState,
    val bytes: Long,
    val total: Long,
    val error: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(tableName = "stream_cache", primaryKeys = ["accountId", "fileId"])
data class StreamCacheEntity(val accountId: Long, val fileId: Int, val mediaKey: String, val bytes: Long, val lastUsedAt: Long)

@Entity(tableName = "probe_result")
data class ProbeResultEntity(@PrimaryKey val mediaKey: String, val json: String, val probedAt: Long)

@Entity(tableName = "player_capability_observed", primaryKeys = ["packageName", "versionCode"])
data class PlayerCapabilityObservedEntity(
    val packageName: String,
    val versionCode: Long,
    val flagsJson: String,
    val transportResultsJson: String,
    val testedAt: Long,
)

@Entity(tableName = "session_log", indices = [Index(value = ["sessionId"])])
data class SessionLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val at: Long,
    val event: String,
    val detailJson: String,
)

@Entity(tableName = "sync_tombstone", primaryKeys = ["accountId", "entity", "key"])
data class SyncTombstoneEntity(val accountId: Long, val entity: String, val key: String, val deletedAt: Long)
