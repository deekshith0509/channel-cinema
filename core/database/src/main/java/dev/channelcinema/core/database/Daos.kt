package dev.channelcinema.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Upsert suspend fun upsert(a: AccountEntity)
    @Query("SELECT * FROM account ORDER BY lastActiveAt DESC") fun observeAll(): Flow<List<AccountEntity>>
    @Query("SELECT * FROM account ORDER BY lastActiveAt DESC") suspend fun all(): List<AccountEntity>
    @Query("SELECT * FROM account WHERE accountId = :id") suspend fun get(id: Long): AccountEntity?
    @Query("DELETE FROM account WHERE accountId = :id") suspend fun delete(id: Long)
}

@Dao
interface SourceDao {
    @Upsert suspend fun upsert(s: SourceEntity)
    @Query("SELECT * FROM source WHERE accountId = :a ORDER BY isFavorite DESC, title COLLATE NOCASE")
    fun observe(a: Long): Flow<List<SourceEntity>>
    @Query("SELECT * FROM source WHERE accountId = :a") suspend fun all(a: Long): List<SourceEntity>
    @Query("SELECT * FROM source WHERE accountId = :a AND chatId = :c AND topicId = :t")
    suspend fun get(a: Long, c: Long, t: Long): SourceEntity?
    @Query("SELECT * FROM source WHERE accountId = :a AND chatId = :c AND topicId = :t")
    fun observeOne(a: Long, c: Long, t: Long): Flow<SourceEntity?>
    @Query("UPDATE source SET isFavorite = :fav WHERE accountId = :a AND chatId = :c AND topicId = :t")
    suspend fun setFavorite(a: Long, c: Long, t: Long, fav: Boolean)
    @Query("UPDATE source SET hidden = :h WHERE accountId = :a AND chatId = :c AND topicId = :t")
    suspend fun setHidden(a: Long, c: Long, t: Long, h: Boolean)
    @Query("UPDATE source SET defaultPlayerId = :p WHERE accountId = :a AND chatId = :c AND topicId = :t")
    suspend fun setPlayer(a: Long, c: Long, t: Long, p: String?)
    @Query("UPDATE source SET accessState = :s WHERE accountId = :a AND chatId = :c")
    suspend fun setAccess(a: Long, c: Long, s: dev.channelcinema.core.model.AccessState)
    @Query("UPDATE source SET lastOpenedAt = :at WHERE accountId = :a AND chatId = :c AND topicId = :t")
    suspend fun touch(a: Long, c: Long, t: Long, at: Long)
    @Query("DELETE FROM source WHERE accountId = :a AND chatId = :c AND topicId = :t")
    suspend fun delete(a: Long, c: Long, t: Long)
}

@Dao
interface SourceIndexDao {
    @Upsert suspend fun upsert(s: SourceIndexEntity)
    @Query("SELECT * FROM source_index WHERE accountId = :a AND chatId = :c AND topicId = :t")
    suspend fun get(a: Long, c: Long, t: Long): SourceIndexEntity?
    @Query("SELECT * FROM source_index WHERE accountId = :a AND chatId = :c AND topicId = :t")
    fun observe(a: Long, c: Long, t: Long): Flow<SourceIndexEntity?>
    @Query("SELECT * FROM source_index WHERE accountId = :a") fun observeAll(a: Long): Flow<List<SourceIndexEntity>>
    @Query("SELECT * FROM source_index WHERE accountId = :a") suspend fun all(a: Long): List<SourceIndexEntity>
    @Query("DELETE FROM source_index WHERE accountId = :a AND chatId = :c AND topicId = :t")
    suspend fun delete(a: Long, c: Long, t: Long)
}

@Dao
interface VideoDao {
    @Upsert suspend fun upsertAll(items: List<VideoEntity>)

    @Query("SELECT * FROM video WHERE accountId = :a AND chatId = :c AND messageId IN (:ids)")
    suspend fun getByIds(a: Long, c: Long, ids: List<Long>): List<VideoEntity>

    @Query("SELECT * FROM video WHERE accountId = :a AND chatId = :c AND messageId = :m")
    suspend fun get(a: Long, c: Long, m: Long): VideoEntity?

    @Query("SELECT * FROM video WHERE accountId = :a AND chatId = :c AND messageId = :m")
    fun observe(a: Long, c: Long, m: Long): Flow<VideoEntity?>

    @RawQuery(observedEntities = [VideoEntity::class, WatchStateEntity::class, SourceEntity::class])
    fun observeQuery(q: SupportSQLiteQuery): Flow<List<VideoEntity>>

    @RawQuery suspend fun runQuery(q: SupportSQLiteQuery): List<VideoEntity>

    @Query("UPDATE video SET deleted = 1 WHERE accountId = :a AND chatId = :c AND messageId IN (:ids)")
    suspend fun markDeleted(a: Long, c: Long, ids: List<Long>)

    @Query("DELETE FROM video WHERE accountId = :a AND chatId = :c AND messageId IN (:ids)")
    suspend fun deleteByIds(a: Long, c: Long, ids: List<Long>)

    @Query("UPDATE video SET isProtected = :p WHERE accountId = :a AND chatId = :c")
    suspend fun setProtectedForChat(a: Long, c: Long, p: Boolean)

    @Query("UPDATE video SET durationSec = :d WHERE accountId = :a AND chatId = :c AND messageId = :m")
    suspend fun setDuration(a: Long, c: Long, m: Long, d: Int)

    @Query("UPDATE video SET fileIdCache = :f WHERE accountId = :a AND chatId = :c AND messageId = :m")
    suspend fun setFileId(a: Long, c: Long, m: Long, f: Int)

    @Query("UPDATE video SET seriesId = :sid, season = :s, episode = :e, part = :p, seriesUserOverride = :ov WHERE accountId = :a AND chatId = :c AND messageId = :m")
    suspend fun setSeries(a: Long, c: Long, m: Long, sid: Long?, s: Int?, e: Int?, p: Int?, ov: Boolean)

    @Query("SELECT COUNT(*) FROM video WHERE accountId = :a AND chatId = :c AND topicId = :t AND deleted = 0")
    fun observeCount(a: Long, c: Long, t: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM video WHERE accountId = :a AND chatId = :c AND deleted = 0")
    suspend fun countForChat(a: Long, c: Long): Int

    @Query("SELECT * FROM video WHERE accountId = :a AND chatId = :c AND deleted = 0 ORDER BY date DESC LIMIT :limit")
    suspend fun newestForChat(a: Long, c: Long, limit: Int): List<VideoEntity>

    @Query("SELECT * FROM video WHERE accountId = :a AND chatId = :c AND deleted = 0 ORDER BY date ASC LIMIT :limit OFFSET :offset")
    suspend fun page(a: Long, c: Long, limit: Int, offset: Int): List<VideoEntity>

    @Query("SELECT * FROM video WHERE accountId = :a AND seriesId = :sid AND deleted = 0")
    fun observeSeries(a: Long, sid: Long): Flow<List<VideoEntity>>

    @Query("SELECT * FROM video WHERE accountId = :a AND chatId = :c AND topicId = :t AND deleted = 0 AND seriesUserOverride = 0")
    suspend fun autoSeriesCandidates(a: Long, c: Long, t: Long): List<VideoEntity>

    @Query("DELETE FROM video WHERE accountId = :a") suspend fun deleteAccount(a: Long)
    @Query("DELETE FROM video WHERE accountId = :a AND chatId = :c AND topicId = :t") suspend fun deleteSource(a: Long, c: Long, t: Long)

    @Query("SELECT * FROM video WHERE accountId = :a AND deleted = 0 AND date > :since ORDER BY date DESC LIMIT :limit")
    fun observeRecent(a: Long, since: Long, limit: Int): Flow<List<VideoEntity>>
}

@Dao
interface SeriesDao {
    @Upsert suspend fun upsert(s: SeriesEntity)
    @Query("SELECT * FROM series WHERE accountId = :a AND chatId = :c AND topicId = :t") fun observeForSource(a: Long, c: Long, t: Long): Flow<List<SeriesEntity>>
    @Query("SELECT * FROM series WHERE accountId = :a AND chatId = :c AND topicId = :t AND normalizedName = :n LIMIT 1")
    suspend fun findByName(a: Long, c: Long, t: Long, n: String): SeriesEntity?
    @Query("SELECT * FROM series WHERE accountId = :a AND seriesId = :sid") suspend fun get(a: Long, sid: Long): SeriesEntity?
    @Query("SELECT * FROM series WHERE accountId = :a AND seriesId = :sid") fun observe(a: Long, sid: Long): Flow<SeriesEntity?>
    @Query("SELECT COALESCE(MAX(seriesId), 0) + 1 FROM series WHERE accountId = :a") suspend fun nextId(a: Long): Long
    @Query("DELETE FROM series WHERE accountId = :a") suspend fun deleteAccount(a: Long)
    @Query("DELETE FROM series WHERE accountId = :a AND seriesId NOT IN (SELECT DISTINCT seriesId FROM video WHERE accountId = :a AND seriesId IS NOT NULL) AND userCreated = 0")
    suspend fun pruneEmpty(a: Long)
}

@Dao
interface WatchDao {
    @Upsert suspend fun upsert(w: WatchStateEntity)
    @Query("SELECT * FROM watch_state WHERE accountId = :a AND chatId = :c AND messageId = :m") suspend fun get(a: Long, c: Long, m: Long): WatchStateEntity?
    @Query("SELECT * FROM watch_state WHERE accountId = :a AND chatId = :c AND messageId = :m") fun observe(a: Long, c: Long, m: Long): Flow<WatchStateEntity?>
    @Query("SELECT * FROM watch_state WHERE accountId = :a") fun observeAll(a: Long): Flow<List<WatchStateEntity>>
    @Query("SELECT * FROM watch_state WHERE accountId = :a") suspend fun all(a: Long): List<WatchStateEntity>
    @Query("SELECT * FROM watch_state WHERE accountId = :a AND chatId = :c") fun observeForChat(a: Long, c: Long): Flow<List<WatchStateEntity>>
    @Query("DELETE FROM watch_state WHERE accountId = :a AND chatId = :c AND messageId = :m") suspend fun delete(a: Long, c: Long, m: Long)
    @Query("DELETE FROM watch_state WHERE accountId = :a") suspend fun deleteAccount(a: Long)

    @Query(
        "SELECT v.* FROM video v JOIN watch_state w ON w.accountId = v.accountId AND w.chatId = v.chatId AND w.messageId = v.messageId " +
            "WHERE v.accountId = :a AND v.deleted = 0 AND w.positionMs > 0 AND w.completed = 0 AND w.updatedAt > :since " +
            "ORDER BY w.updatedAt DESC LIMIT :limit",
    )
    fun observeContinueWatching(a: Long, since: Long, limit: Int): Flow<List<VideoEntity>>

    @Query(
        "SELECT v.* FROM video v JOIN watch_state w ON w.accountId = v.accountId AND w.chatId = v.chatId AND w.messageId = v.messageId " +
            "WHERE v.accountId = :a AND v.deleted = 0 ORDER BY w.lastPlayedAt DESC LIMIT :limit",
    )
    fun observeRecentlyWatched(a: Long, limit: Int): Flow<List<VideoEntity>>
}

@Dao
interface BookmarkDao {
    @Insert suspend fun insert(b: BookmarkEntity): Long
    @Upsert suspend fun upsert(b: BookmarkEntity)
    @Query("SELECT * FROM bookmark WHERE accountId = :a AND chatId = :c AND messageId = :m ORDER BY positionMs") fun observeFor(a: Long, c: Long, m: Long): Flow<List<BookmarkEntity>>
    @Query("SELECT * FROM bookmark WHERE accountId = :a") suspend fun all(a: Long): List<BookmarkEntity>
    @Query("DELETE FROM bookmark WHERE id = :id") suspend fun delete(id: Long)
    @Query("UPDATE bookmark SET stale = 1 WHERE accountId = :a AND chatId = :c AND messageId = :m") suspend fun markStale(a: Long, c: Long, m: Long)
    @Query("DELETE FROM bookmark WHERE accountId = :a") suspend fun deleteAccount(a: Long)
}

@Dao
interface ListDao {
    @Insert suspend fun insertList(l: ListEntity): Long
    @Upsert suspend fun upsertList(l: ListEntity)
    @Query("SELECT * FROM list WHERE accountId = :a ORDER BY kind, name COLLATE NOCASE") fun observeLists(a: Long): Flow<List<ListEntity>>
    @Query("SELECT * FROM list WHERE accountId = :a") suspend fun lists(a: Long): List<ListEntity>
    @Query("SELECT * FROM list WHERE accountId = :a AND kind = 'WATCH_LATER' LIMIT 1") suspend fun watchLater(a: Long): ListEntity?
    @Query("UPDATE list SET name = :name, updatedAt = :at WHERE id = :id") suspend fun rename(id: Long, name: String, at: Long)
    @Query("DELETE FROM list WHERE id = :id") suspend fun deleteList(id: Long)
    @Query("DELETE FROM list_item WHERE listId = :id") suspend fun deleteItemsOf(id: Long)

    @Upsert suspend fun upsertItem(i: ListItemEntity)
    @Query("SELECT * FROM list_item WHERE listId = :id ORDER BY position") fun observeItems(id: Long): Flow<List<ListItemEntity>>
    @Query("SELECT * FROM list_item WHERE accountId = :a") suspend fun allItems(a: Long): List<ListItemEntity>
    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM list_item WHERE listId = :id") suspend fun nextPosition(id: Long): Int
    @Query("DELETE FROM list_item WHERE listId = :id AND chatId = :c AND messageId = :m") suspend fun removeItem(id: Long, c: Long, m: Long)
    @Query("SELECT COUNT(*) > 0 FROM list_item WHERE listId = :id AND chatId = :c AND messageId = :m") fun observeContains(id: Long, c: Long, m: Long): Flow<Boolean>
    @Query("DELETE FROM list_item WHERE accountId = :a") suspend fun deleteItemsOfAccount(a: Long)
    @Query("DELETE FROM list WHERE accountId = :a") suspend fun deleteListsOfAccount(a: Long)

    @Query(
        "SELECT v.* FROM list_item li JOIN video v ON v.accountId = li.accountId AND v.chatId = li.chatId AND v.messageId = li.messageId " +
            "WHERE li.listId = :id AND v.deleted = 0 ORDER BY li.position",
    )
    fun observeVideos(id: Long): Flow<List<VideoEntity>>
}

@Dao
interface QueueDao {
    @Query("SELECT * FROM queue_item WHERE accountId = :a ORDER BY position") fun observe(a: Long): Flow<List<QueueItemEntity>>
    @Query("SELECT * FROM queue_item WHERE accountId = :a ORDER BY position") suspend fun all(a: Long): List<QueueItemEntity>
    @Query("DELETE FROM queue_item WHERE accountId = :a") suspend fun clear(a: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAll(items: List<QueueItemEntity>)

    @Transaction
    suspend fun replace(a: Long, items: List<QueueItemEntity>) {
        clear(a)
        insertAll(items)
    }

    @Query(
        "SELECT v.* FROM queue_item q JOIN video v ON v.accountId = q.accountId AND v.chatId = q.chatId AND v.messageId = q.messageId " +
            "WHERE q.accountId = :a AND v.deleted = 0 ORDER BY q.position",
    )
    fun observeVideos(a: Long): Flow<List<VideoEntity>>
}

@Dao
interface DownloadDao {
    @Upsert suspend fun upsert(d: DownloadEntity)
    @Query("SELECT * FROM download WHERE accountId = :a ORDER BY createdAt DESC") fun observe(a: Long): Flow<List<DownloadEntity>>
    @Query("SELECT * FROM download WHERE accountId = :a") suspend fun all(a: Long): List<DownloadEntity>
    @Query("SELECT * FROM download WHERE accountId = :a AND chatId = :c AND messageId = :m") suspend fun get(a: Long, c: Long, m: Long): DownloadEntity?
    @Query("SELECT * FROM download WHERE accountId = :a AND chatId = :c AND messageId = :m") fun observeOne(a: Long, c: Long, m: Long): Flow<DownloadEntity?>
    @Query("DELETE FROM download WHERE accountId = :a AND chatId = :c AND messageId = :m") suspend fun delete(a: Long, c: Long, m: Long)
    @Query("DELETE FROM download WHERE accountId = :a") suspend fun deleteAccount(a: Long)
    @Query("SELECT fileId FROM download WHERE accountId = :a") suspend fun fileIds(a: Long): List<Int>
}

@Dao
interface StreamCacheDao {
    @Upsert suspend fun upsert(e: StreamCacheEntity)
    @Query("SELECT * FROM stream_cache WHERE accountId = :a") suspend fun all(a: Long): List<StreamCacheEntity>
    @Query("DELETE FROM stream_cache WHERE accountId = :a AND fileId = :f") suspend fun delete(a: Long, f: Int)
    @Query("DELETE FROM stream_cache WHERE accountId = :a") suspend fun deleteAccount(a: Long)
}

@Dao
interface ProbeDao {
    @Upsert suspend fun upsert(p: ProbeResultEntity)
    @Query("SELECT * FROM probe_result WHERE mediaKey = :k") suspend fun get(k: String): ProbeResultEntity?
    @Query("SELECT * FROM probe_result WHERE mediaKey = :k") fun observe(k: String): Flow<ProbeResultEntity?>
    @Query("SELECT COUNT(*) FROM probe_result WHERE probedAt > :since") suspend fun countSince(since: Long): Int
}

@Dao
interface CapabilityDao {
    @Upsert suspend fun upsert(c: PlayerCapabilityObservedEntity)
    @Query("SELECT * FROM player_capability_observed") fun observeAll(): Flow<List<PlayerCapabilityObservedEntity>>
    @Query("SELECT * FROM player_capability_observed") suspend fun all(): List<PlayerCapabilityObservedEntity>
    @Query("SELECT * FROM player_capability_observed WHERE packageName = :p AND versionCode = :v") suspend fun get(p: String, v: Long): PlayerCapabilityObservedEntity?
}

@Dao
interface SessionLogDao {
    @Insert suspend fun insert(e: SessionLogEntity)
    @Query("SELECT * FROM session_log WHERE sessionId = :s ORDER BY at") suspend fun forSession(s: String): List<SessionLogEntity>
    @Query("SELECT * FROM session_log ORDER BY id DESC LIMIT :limit") suspend fun recent(limit: Int): List<SessionLogEntity>
    @Query("SELECT * FROM session_log ORDER BY id DESC LIMIT :limit") fun observeRecent(limit: Int): Flow<List<SessionLogEntity>>
    @Query("DELETE FROM session_log WHERE id <= (SELECT MAX(id) FROM session_log) - :keep") suspend fun trim(keep: Int)
    @Query("DELETE FROM session_log") suspend fun clear()
}

@Dao
interface TombstoneDao {
    @Upsert suspend fun upsert(t: SyncTombstoneEntity)
    @Query("SELECT * FROM sync_tombstone WHERE accountId = :a") suspend fun all(a: Long): List<SyncTombstoneEntity>
    @Query("DELETE FROM sync_tombstone WHERE accountId = :a") suspend fun deleteAccount(a: Long)
}

enum class WatchedFilter { ALL, UNWATCHED, WATCHED }
enum class VideoSort { DATE_DESC, DATE_ASC, NAME, SIZE_DESC, DURATION_DESC }
enum class DurationBucket(val minSec: Int, val maxSec: Int) { SHORT(0, 300), MEDIUM(300, 1800), LONG(1800, 7200), VERY_LONG(7200, Int.MAX_VALUE) }

data class SourceRef(val chatId: Long, val topicId: Long)

data class VideoFilter(
    val accountId: Long,
    val sources: List<SourceRef>? = null,
    val query: String? = null,
    val kinds: Set<dev.channelcinema.core.model.VideoKind> = emptySet(),
    val extensions: Set<String> = emptySet(),
    val minSize: Long? = null,
    val maxSize: Long? = null,
    val durations: Set<DurationBucket> = emptySet(),
    val dateFrom: Long? = null,
    val dateTo: Long? = null,
    val minHeight: Int? = null,
    val watched: WatchedFilter = WatchedFilter.ALL,
    val albumId: Long? = null,
    val sort: VideoSort = VideoSort.DATE_DESC,
    val limit: Int = 200,
    val includeHiddenSources: Boolean = false,
)

object VideoQueries {
    fun ftsMatch(raw: String): String? = raw.replace("\"", " ").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        .joinToString(" ") { "\"$it\"*" }.ifEmpty { null }

    fun build(f: VideoFilter): SupportSQLiteQuery {
        val args = ArrayList<Any>()
        val sql = StringBuilder("SELECT v.* FROM video v ")
        val match = f.query?.let { ftsMatch(it) }
        if (match != null) sql.append("JOIN video_fts ON v.rowid = video_fts.docid ")
        sql.append("LEFT JOIN watch_state w ON w.accountId = v.accountId AND w.chatId = v.chatId AND w.messageId = v.messageId ")
        if (!f.includeHiddenSources) {
            sql.append("JOIN source s ON s.accountId = v.accountId AND s.chatId = v.chatId AND (s.topicId = v.topicId OR s.topicId = 0) AND s.hidden = 0 ")
        }
        sql.append("WHERE v.accountId = ? AND v.deleted = 0 ")
        args += f.accountId
        if (match != null) {
            sql.append("AND video_fts MATCH ? ")
            args += match
        }
        f.sources?.takeIf { it.isNotEmpty() }?.let { list ->
            sql.append("AND (").append(list.joinToString(" OR ") { if (it.topicId == 0L) "v.chatId = ?" else "(v.chatId = ? AND v.topicId = ?)" }).append(") ")
            list.forEach { args += it.chatId; if (it.topicId != 0L) args += it.topicId }
        }
        if (f.kinds.isNotEmpty()) {
            sql.append("AND v.kind IN (").append(f.kinds.joinToString(",") { "?" }).append(") ")
            f.kinds.forEach { args += it.name }
        }
        if (f.extensions.isNotEmpty()) {
            sql.append("AND v.ext IN (").append(f.extensions.joinToString(",") { "?" }).append(") ")
            f.extensions.forEach { args += it.lowercase() }
        }
        f.minSize?.let { sql.append("AND v.sizeBytes >= ? "); args += it }
        f.maxSize?.let { sql.append("AND v.sizeBytes <= ? "); args += it }
        if (f.durations.isNotEmpty()) {
            sql.append("AND (").append(f.durations.joinToString(" OR ") { "(v.durationSec >= ? AND v.durationSec < ?)" }).append(") ")
            f.durations.forEach { args += it.minSec; args += it.maxSec }
        }
        f.dateFrom?.let { sql.append("AND v.date >= ? "); args += it }
        f.dateTo?.let { sql.append("AND v.date <= ? "); args += it }
        f.minHeight?.let { sql.append("AND v.height >= ? "); args += it }
        f.albumId?.let { sql.append("AND v.albumId = ? "); args += it }
        when (f.watched) {
            WatchedFilter.UNWATCHED -> sql.append("AND (w.completed IS NULL OR w.completed = 0) ")
            WatchedFilter.WATCHED -> sql.append("AND w.completed = 1 ")
            WatchedFilter.ALL -> Unit
        }
        sql.append("GROUP BY v.accountId, v.chatId, v.messageId ")
        sql.append(
            when (f.sort) {
                VideoSort.DATE_DESC -> "ORDER BY v.date DESC, v.messageId DESC "
                VideoSort.DATE_ASC -> "ORDER BY v.date ASC, v.messageId ASC "
                VideoSort.NAME -> "ORDER BY v.title COLLATE NOCASE ASC "
                VideoSort.SIZE_DESC -> "ORDER BY v.sizeBytes DESC "
                VideoSort.DURATION_DESC -> "ORDER BY v.durationSec DESC "
            },
        )
        sql.append("LIMIT ?")
        args += f.limit
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }
}
