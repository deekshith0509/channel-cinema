package dev.channelcinema.app

import dev.channelcinema.core.database.DownloadEntity
import dev.channelcinema.core.database.ListEntity
import dev.channelcinema.core.database.ListItemEntity
import dev.channelcinema.core.database.QueueItemEntity
import dev.channelcinema.core.database.WatchStateEntity
import dev.channelcinema.core.database.BookmarkEntity
import dev.channelcinema.core.mediainfo.Compatibility
import dev.channelcinema.core.mediainfo.MediaProbe
import dev.channelcinema.core.model.DownloadState
import dev.channelcinema.core.model.EndReason
import dev.channelcinema.core.model.VideoItem
import dev.channelcinema.core.model.WatchSource
import dev.channelcinema.core.playback.PlayRequestResult
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import dev.channelcinema.core.playback.TgStreamUri
import org.drinkless.tdlib.TdApi

suspend fun AppGraph.markWatched(a: Long, chat: Long, msg: Long, done: Boolean) {
    val v = db.videos().get(a, chat, msg) ?: return
    val old = db.watch().get(a, chat, msg)
    val now = System.currentTimeMillis()
    db.watch().upsert(WatchStateEntity(a, chat, msg, v.mediaKey, 0, old?.durationMs, done, WatchSource.MANUAL, old?.playerId, now, old?.lastPlayedAt ?: now))
}

suspend fun AppGraph.addToWatchLater(items: List<Pair<Long, Long>>) {
    val a = accountId.value
    val list = db.lists().watchLater(a) ?: return
    val now = System.currentTimeMillis()
    items.forEach { (c, m) -> db.lists().upsertItem(ListItemEntity(list.id, c, m, a, db.lists().nextPosition(list.id), now)) }
}

suspend fun AppGraph.addToQueue(chat: Long, msg: Long) {
    val a = accountId.value
    val cur = db.queue().all(a)
    if (cur.any { it.chatId == chat && it.messageId == msg }) return
    db.queue().replace(a, cur + QueueItemEntity(a, cur.size, chat, msg))
}

suspend fun AppGraph.addBookmark(v: VideoItem, positionMs: Long, label: String = "") {
    db.bookmarks().insert(BookmarkEntity(accountId = v.accountId, chatId = v.chatId, messageId = v.messageId, mediaKey = v.mediaKey, positionMs = positionMs, label = label, createdAt = System.currentTimeMillis(), stale = false))
}

/** Position from the built-in player; completion uses max(30 s, 5%). */
suspend fun AppGraph.savePosition(v: VideoItem, pos: Long, dur: Long?) {
    val now = System.currentTimeMillis()
    val duration = dur ?: v.durationSec?.let { it * 1000L }
    val threshold = duration?.let { maxOf(30_000L, it / 20) } ?: 30_000L
    val done = duration != null && pos >= duration - threshold
    db.watch().upsert(WatchStateEntity(v.accountId, v.chatId, v.messageId, v.mediaKey, if (done) 0 else pos, duration, done, WatchSource.IN_APP, "built_in", now, now))
}

/** User-initiated offline download (non-protected only); progress is mirrored into the download table. */
suspend fun AppGraph.startDownload(v: VideoItem) {
    val r = eligibility.check(v)
    val cm = r.classified
    if (!r.eligibility.externalAllowed || cm == null) return
    val file = cm.file
    val now = System.currentTimeMillis()
    db.downloads().upsert(DownloadEntity(v.accountId, v.chatId, v.messageId, file.id, v.mediaKey, DownloadState.RUNNING, file.local.downloadedSize, r.eligibility.length, null, now, now))
    scope.launch {
        td.updates.filterIsInstance<TdApi.UpdateFile>().first { u ->
            if (u.file.id != file.id) return@first false
            val done = u.file.local.isDownloadingCompleted
            db.downloads().upsert(DownloadEntity(v.accountId, v.chatId, v.messageId, file.id, v.mediaKey, if (done) DownloadState.DONE else if (u.file.local.isDownloadingActive) DownloadState.RUNNING else DownloadState.PAUSED, u.file.local.downloadedSize, r.eligibility.length, null, now, System.currentTimeMillis()))
            done
        }
    }
    td.send(TdApi.DownloadFile(file.id, 8, 0, 0, false))
}

@UnstableApi
suspend fun AppGraph.probe(v: VideoItem): String {
    val res = playback.playBuiltIn(v) as? PlayRequestResult.BuiltIn ?: return "Can't probe: not available."
    val session = playback.sessions.find(res.sessionId) ?: return "Session ended."
    return try {
        val p = MediaProbe(app, playback.sessions::find).probe(res.sessionId, TgStreamUri.parse(res.uri)!!.second)
        val j = p.json
        p.durationMs?.let { if (v.durationSec == null) db.videos().setDuration(v.accountId, v.chatId, v.messageId, (it / 1000).toInt()) }
        val video = j.getJSONArray("video")
        val audio = j.getJSONArray("audio")
        val audioMimes = (0 until audio.length()).map { audio.getJSONObject(it).getString("mime") }
        val vm = if (video.length() > 0) video.getJSONObject(0) else null
        buildString {
            vm?.let { append("Video ${it.getString("codec")} ${it.getInt("w")}x${it.getInt("h")}\n") }
            append("Audio: ${audioMimes.joinToString()}\n")
            append("Subtitles: ${j.getJSONArray("subtitles").length()}\n")
            append("Built-in: ${Compatibility.builtInHint(vm?.getString("mime"), audioMimes)}\n")
            Compatibility.externalHint(audioMimes).forEach { append(it).append('\n') }
            append("(hints, not guarantees)")
        }
    } catch (e: Exception) {
        "Probe failed: ${e.message}"
    } finally {
        playback.sessions.endSession(res.sessionId, EndReason.USER_STOP)
    }
}
