package dev.channelcinema.core.sync

import dev.channelcinema.core.database.AppDatabase
import dev.channelcinema.core.database.ListItemEntity
import dev.channelcinema.core.database.WatchStateEntity
import dev.channelcinema.core.model.WatchSource
import dev.channelcinema.core.telegram.TdGateway
import dev.channelcinema.core.telegram.read
import kotlinx.coroutines.delay
import org.drinkless.tdlib.TdApi
import java.io.File

/** Saved Messages sync (§12.3). Opt-in; one gzip JSON document with the caption #ChannelCinemaSync. */
class SavedMessagesSync(
    private val gateway: TdGateway,
    private val db: AppDatabase,
    private val accountId: () -> Long,
    private val deviceId: String,
    private val tmpDir: File,
) {
    private suspend fun savedChat(): Long = gateway.send(TdApi.CreatePrivateChat(gateway.send(TdApi.GetMe()).id, false)).id

    private suspend fun snapshot(): SyncPayload {
        val a = accountId()
        val watch = db.watch().all(a).map { SyncWatch(it.chatId, it.messageId, it.mediaKey, it.positionMs, it.durationMs, it.completed, it.updatedAt) }
        val lists = db.lists().lists(a).map { SyncList(it.id, it.name, it.kind.name, it.updatedAt) }
        val items = db.lists().allItems(a).map { SyncListItem(it.listId, it.chatId, it.messageId, "", it.position, it.addedAt) }
        val marks = db.bookmarks().all(a).map { SyncBookmark(it.chatId, it.messageId, it.mediaKey, it.positionMs, it.label, it.createdAt) }
        val tomb = db.tombstones().all(a).map { SyncTombstone(it.entity, it.key, it.deletedAt) }
        return SyncPayload(1, deviceId, System.currentTimeMillis(), watch, lists, items, marks, tomb)
    }

    private suspend fun findRemote(chat: Long): TdApi.Message? =
        gateway.read(TdApi.SearchChatMessages(chat, null, "#ChannelCinemaSync", null, 0, 0, 5, TdApi.SearchMessagesFilterDocument())).messages
            ?.filter { (it.content as? TdApi.MessageDocument)?.document?.fileName == FILE_NAME }
            ?.maxByOrNull { it.date }

    private suspend fun download(m: TdApi.Message): ByteArray {
        val doc = (m.content as TdApi.MessageDocument).document.document
        val f = gateway.send(TdApi.DownloadFile(doc.id, 16, 0, 0, true))
        return File(f.local.path).readBytes()
    }

    suspend fun syncNow(): Int {
        val chat = savedChat()
        val local = snapshot()
        val remote = findRemote(chat)?.let { runCatching { SyncMerge.decode(download(it)) }.getOrNull() }
        val merged = if (remote == null) local else SyncMerge.merge(local, remote)
        val a = accountId()
        merged.watch.forEach { w ->
            val cur = db.watch().get(a, w.chatId, w.messageId)
            if (cur == null || cur.updatedAt < w.updatedAt) {
                db.watch().upsert(WatchStateEntity(a, w.chatId, w.messageId, w.mediaKey, w.positionMs, w.durationMs, w.completed, WatchSource.MANUAL, null, w.updatedAt, w.updatedAt))
            }
        }
        val file = File(tmpDir, FILE_NAME).also { it.parentFile?.mkdirs(); it.writeBytes(SyncMerge.encode(merged)) }
        val old = findRemote(chat)
        gateway.send(
            TdApi.SendMessage(
                chat, null, null, null, null,
                TdApi.InputMessageDocument(TdApi.InputDocument(TdApi.InputFileLocal(file.absolutePath), null, true), TdApi.FormattedText("#ChannelCinemaSync", null)),
            ),
        )
        delay(500)
        old?.let { runCatching { gateway.send(TdApi.DeleteMessages(chat, longArrayOf(it.id), true)) } }
        return merged.watch.size
    }

    companion object {
        const val FILE_NAME = "channel-cinema-sync.json.gz"
    }
}
