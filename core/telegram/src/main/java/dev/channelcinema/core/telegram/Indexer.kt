package dev.channelcinema.core.telegram

import dev.channelcinema.core.database.AppDatabase
import dev.channelcinema.core.database.SourceIndexEntity
import dev.channelcinema.core.database.SeriesRepository
import dev.channelcinema.core.database.VideoEntity
import dev.channelcinema.core.database.toEntity
import dev.channelcinema.core.model.TdException
import dev.channelcinema.core.model.VideoItem
import kotlinx.coroutines.delay
import org.drinkless.tdlib.TdApi

/** Incremental, newest-first video indexing per source (§5.7). */
class Indexer(
    private val gateway: TdGateway,
    private val db: AppDatabase,
    private val accountId: () -> Long,
    private val options: () -> ClassifyOptions = { ClassifyOptions() },
    private val now: () -> Long = System::currentTimeMillis,
    private val requestSpacingMs: Long = 300,
) {
    private val series = SeriesRepository(db)
    private val protectedChats = HashMap<Long, Boolean>()
    private var lastRequestAt = 0L

    private fun topic(topicId: Long): TdApi.MessageTopic? = if (topicId == 0L) null else TdApi.MessageTopicForum(topicId.toInt())

    private suspend fun throttle() {
        val wait = lastRequestAt + requestSpacingMs - now()
        if (wait > 0) delay(wait)
        lastRequestAt = now()
    }

    private suspend fun isProtected(chatId: Long): Boolean = protectedChats.getOrPut(chatId) {
        runCatching { gateway.send(TdApi.GetChat(chatId)).hasProtectedContent }.getOrDefault(false)
    }

    fun setChatProtected(chatId: Long, value: Boolean) {
        protectedChats[chatId] = value
    }

    private suspend fun page(chatId: Long, topicId: Long, from: Long, filter: TdApi.SearchMessagesFilter): TdApi.FoundChatMessages {
        throttle()
        return gateway.read(TdApi.SearchChatMessages(chatId, topic(topicId), "", null, from, 0, 100, filter))
    }

    /** Merges fresh classification into existing rows, keeping series overrides and flagging replaced media. */
    private suspend fun upsert(chatId: Long, messages: List<TdApi.Message>): Pair<Int, Long> {
        if (messages.isEmpty()) return 0 to 0L
        val a = accountId()
        val prot = isProtected(chatId)
        val classified = messages.mapNotNull { MessageClassifier.classify(a, it, prot, options()) }.map { it.item }
        val existing = db.videos().getByIds(a, chatId, classified.map { it.messageId }).associateBy { it.messageId }
        val rows = classified.map { merge(it, existing[it.messageId]) }
        db.videos().upsertAll(rows)
        return rows.size to (messages.maxOfOrNull { it.id } ?: 0L)
    }

    private suspend fun merge(fresh: VideoItem, old: VideoEntity?): VideoEntity {
        val e = fresh.toEntity()
        if (old == null) return e
        var out = e.copy(
            seriesId = old.seriesId, season = old.season, episode = old.episode, part = old.part, seriesUserOverride = old.seriesUserOverride,
            durationSec = e.durationSec ?: old.durationSec, mediaReplacedAt = old.mediaReplacedAt,
        )
        if (old.mediaKey != e.mediaKey) {
            out = out.copy(mediaReplacedAt = now(), durationSec = e.durationSec)
            db.watch().delete(old.accountId, old.chatId, old.messageId)
            db.bookmarks().markStale(old.accountId, old.chatId, old.messageId)
        }
        return out
    }

    private suspend fun loadIndex(chatId: Long, topicId: Long) =
        db.sourceIndex().get(accountId(), chatId, topicId) ?: SourceIndexEntity(accountId(), chatId, topicId)

    /** First open: one page of videos and one of documents, then the catalog can render. */
    suspend fun indexFirstPage(chatId: Long, topicId: Long = 0) {
        var st = loadIndex(chatId, topicId)
        var newest = st.newestMessageId
        if (!st.videoComplete && st.oldestVideoCursor == 0L) {
            val p = page(chatId, topicId, 0, TdApi.SearchMessagesFilterVideo())
            val (_, maxId) = upsert(chatId, p.messages.orEmpty().toList())
            newest = maxOf(newest, maxId)
            st = st.copy(oldestVideoCursor = p.nextFromMessageId, videoComplete = p.nextFromMessageId == 0L)
            db.sourceIndex().upsert(st.copy(newestMessageId = newest))
        }
        if (!st.docComplete && st.oldestDocCursor == 0L) {
            val p = page(chatId, topicId, 0, TdApi.SearchMessagesFilterDocument())
            val (_, maxId) = upsert(chatId, p.messages.orEmpty().toList())
            newest = maxOf(newest, maxId)
            st = st.copy(oldestDocCursor = p.nextFromMessageId, docComplete = p.nextFromMessageId == 0L)
            db.sourceIndex().upsert(st.copy(newestMessageId = newest))
        }
        series.regroup(accountId(), chatId, topicId)
    }

    /** Walks older pages from the persisted cursors; progress is saved after every page so it can resume. */
    suspend fun backfill(chatId: Long, topicId: Long = 0, maxPages: Int = Int.MAX_VALUE): Int {
        var pages = 0
        var st = loadIndex(chatId, topicId)
        while (pages < maxPages && (!st.videoComplete || !st.docComplete)) {
            if (!st.videoComplete) {
                val p = page(chatId, topicId, st.oldestVideoCursor, TdApi.SearchMessagesFilterVideo())
                upsert(chatId, p.messages.orEmpty().toList())
                st = st.copy(oldestVideoCursor = p.nextFromMessageId, videoComplete = p.messages.isNullOrEmpty() || p.nextFromMessageId == 0L)
                db.sourceIndex().upsert(st)
                pages++
            }
            if (!st.docComplete && pages < maxPages) {
                val p = page(chatId, topicId, st.oldestDocCursor, TdApi.SearchMessagesFilterDocument())
                upsert(chatId, p.messages.orEmpty().toList())
                st = st.copy(oldestDocCursor = p.nextFromMessageId, docComplete = p.messages.isNullOrEmpty() || p.nextFromMessageId == 0L)
                db.sourceIndex().upsert(st)
                pages++
            }
        }
        series.regroup(accountId(), chatId, topicId)
        return pages
    }

    /** Fetches posts newer than the newest known one. */
    suspend fun fetchNewer(chatId: Long, topicId: Long = 0): Int {
        var st = loadIndex(chatId, topicId)
        val known = st.newestMessageId
        if (known == 0L) return 0
        var added = 0
        var newest = known
        for (filter in listOf<TdApi.SearchMessagesFilter>(TdApi.SearchMessagesFilterVideo(), TdApi.SearchMessagesFilterDocument())) {
            var from = 0L
            while (true) {
                val p = page(chatId, topicId, from, filter)
                val msgs = p.messages.orEmpty().toList()
                val fresh = msgs.filter { it.id > known }
                val (n, maxId) = upsert(chatId, fresh)
                added += n
                newest = maxOf(newest, maxId)
                if (fresh.size < msgs.size || p.nextFromMessageId == 0L || msgs.isEmpty()) break
                from = p.nextFromMessageId
            }
        }
        st = loadIndex(chatId, topicId)
        db.sourceIndex().upsert(st.copy(newestMessageId = newest))
        if (added > 0) series.regroup(accountId(), chatId, topicId)
        return added
    }

    /** Approximate counts, refreshed at most every 6 hours. */
    suspend fun refreshCounts(chatId: Long, topicId: Long = 0, force: Boolean = false) {
        val st = loadIndex(chatId, topicId)
        if (!force && now() - st.countsAt < COUNT_TTL_MS) return
        throttle()
        val v = gateway.read(TdApi.GetChatMessageCount(chatId, topic(topicId), TdApi.SearchMessagesFilterVideo(), false)).count
        throttle()
        val d = gateway.read(TdApi.GetChatMessageCount(chatId, topic(topicId), TdApi.SearchMessagesFilterDocument(), false)).count
        db.sourceIndex().upsert(loadIndex(chatId, topicId).copy(approxVideoCount = v, approxDocCount = d, countsAt = now()))
    }

    /** Marks messages that no longer exist; null results from getMessages mean deleted. */
    suspend fun reconcile(chatId: Long, messageIds: List<Long>): Int {
        var removed = 0
        for (batch in messageIds.chunked(100)) {
            throttle()
            val res = gateway.read(TdApi.GetMessages(chatId, batch.toLongArray()))
            val present = res.messages.orEmpty().filterNotNull().map { it.id }.toSet()
            val gone = batch.filter { it !in present }
            if (gone.isNotEmpty()) {
                db.videos().markDeleted(accountId(), chatId, gone)
                removed += gone.size
            }
        }
        val st = loadIndex(chatId, 0)
        db.sourceIndex().upsert(st.copy(lastReconcileAt = now()))
        return removed
    }

    // --- live updates (only for chats that are added sources) ---

    suspend fun onUpdate(u: TdApi.Update, isSource: (Long) -> Boolean) {
        when (u) {
            is TdApi.UpdateNewMessage -> if (isSource(u.message.chatId)) {
                upsert(u.message.chatId, listOf(u.message))
                touchNewest(u.message.chatId, u.message.id)
                regroupFor(u.message.chatId, MessageClassifier.topicOf(u.message))
            }
            is TdApi.UpdateMessageContent -> if (isSource(u.chatId)) refreshMessage(u.chatId, u.messageId)
            is TdApi.UpdateMessageEdited -> if (isSource(u.chatId)) refreshMessage(u.chatId, u.messageId)
            is TdApi.UpdateDeleteMessages -> if (isSource(u.chatId) && u.isPermanent && !u.fromCache) {
                db.videos().deleteByIds(accountId(), u.chatId, u.messageIds.toList())
            }
            is TdApi.UpdateChatHasProtectedContent -> {
                protectedChats[u.chatId] = u.hasProtectedContent
                if (isSource(u.chatId)) db.videos().setProtectedForChat(accountId(), u.chatId, u.hasProtectedContent)
            }
            else -> Unit
        }
    }

    private suspend fun touchNewest(chatId: Long, messageId: Long) {
        val st = loadIndex(chatId, 0)
        if (messageId > st.newestMessageId && st.newestMessageId > 0) db.sourceIndex().upsert(st.copy(newestMessageId = messageId))
    }

    private suspend fun regroupFor(chatId: Long, topicId: Long) = series.regroup(accountId(), chatId, topicId)

    private suspend fun refreshMessage(chatId: Long, messageId: Long) {
        val msg = try {
            gateway.send(TdApi.GetMessage(chatId, messageId))
        } catch (e: TdException) {
            if (e.code == 404) db.videos().deleteByIds(accountId(), chatId, listOf(messageId))
            return
        }
        val a = accountId()
        if (MessageClassifier.classify(a, msg, isProtected(chatId), options()) == null) {
            db.videos().deleteByIds(a, chatId, listOf(messageId))
        } else {
            upsert(chatId, listOf(msg))
        }
    }

    companion object {
        const val COUNT_TTL_MS = 6L * 3600_000
    }
}
