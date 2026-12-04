package dev.channelcinema.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction

@Database(
    entities = [
        AccountEntity::class, SourceEntity::class, SourceIndexEntity::class, VideoEntity::class, VideoFts::class,
        SeriesEntity::class, WatchStateEntity::class, BookmarkEntity::class, ListEntity::class, ListItemEntity::class,
        QueueItemEntity::class, DownloadEntity::class, StreamCacheEntity::class, ProbeResultEntity::class,
        PlayerCapabilityObservedEntity::class, SessionLogEntity::class, SyncTombstoneEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accounts(): AccountDao
    abstract fun sources(): SourceDao
    abstract fun sourceIndex(): SourceIndexDao
    abstract fun videos(): VideoDao
    abstract fun series(): SeriesDao
    abstract fun watch(): WatchDao
    abstract fun bookmarks(): BookmarkDao
    abstract fun lists(): ListDao
    abstract fun queue(): QueueDao
    abstract fun downloads(): DownloadDao
    abstract fun streamCache(): StreamCacheDao
    abstract fun probes(): ProbeDao
    abstract fun capabilities(): CapabilityDao
    abstract fun sessionLog(): SessionLogDao
    abstract fun tombstones(): TombstoneDao

    /** Deletes every row that belongs to [accountId] (logout, §5.4). Probe and capability rows are not account data. */
    suspend fun wipeAccount(accountId: Long) = withTransaction {
        videos().deleteAccount(accountId)
        series().deleteAccount(accountId)
        watch().deleteAccount(accountId)
        bookmarks().deleteAccount(accountId)
        lists().deleteItemsOfAccount(accountId)
        lists().deleteListsOfAccount(accountId)
        queue().clear(accountId)
        downloads().deleteAccount(accountId)
        streamCache().deleteAccount(accountId)
        tombstones().deleteAccount(accountId)
        openHelper.writableDatabase.execSQL("DELETE FROM source_index WHERE accountId = ?", arrayOf(accountId))
        openHelper.writableDatabase.execSQL("DELETE FROM source WHERE accountId = ?", arrayOf(accountId))
        accounts().delete(accountId)
    }

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "channel-cinema.db").build()

        fun inMemory(context: Context): AppDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, AppDatabase::class.java).allowMainThreadQueries().build()
    }
}
