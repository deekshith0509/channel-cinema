package dev.channelcinema.core.sync

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class SyncWatch(val chatId: Long, val messageId: Long, val mediaKey: String, val positionMs: Long, val durationMs: Long?, val completed: Boolean, val updatedAt: Long)
data class SyncList(val id: Long, val name: String, val kind: String, val updatedAt: Long)
data class SyncListItem(val listId: Long, val chatId: Long, val messageId: Long, val mediaKey: String, val position: Int, val updatedAt: Long)
data class SyncBookmark(val chatId: Long, val messageId: Long, val mediaKey: String, val positionMs: Long, val label: String, val createdAt: Long)
data class SyncTombstone(val entity: String, val key: String, val deletedAt: Long)

data class SyncPayload(
    val version: Int = 1,
    val deviceId: String,
    val updatedAt: Long,
    val watch: List<SyncWatch> = emptyList(),
    val lists: List<SyncList> = emptyList(),
    val listItems: List<SyncListItem> = emptyList(),
    val bookmarks: List<SyncBookmark> = emptyList(),
    val tombstones: List<SyncTombstone> = emptyList(),
)

object SyncMerge {
    /** Last writer wins per record; list items union, minus anything a newer tombstone removed. */
    fun merge(a: SyncPayload, b: SyncPayload): SyncPayload {
        val tomb = (a.tombstones + b.tombstones).groupBy { it.entity to it.key }.map { (_, v) -> v.maxBy { it.deletedAt } }
        val tombAt = tomb.associate { (it.entity to it.key) to it.deletedAt }

        val watch = (a.watch + b.watch).groupBy { it.chatId to it.messageId }.map { (_, v) -> v.maxBy { it.updatedAt } }
            .filter { (tombAt["watch" to "${it.chatId}:${it.messageId}"] ?: 0) < it.updatedAt }
        val lists = (a.lists + b.lists).groupBy { it.id }.map { (_, v) -> v.maxBy { it.updatedAt } }
            .filter { (tombAt["list" to it.id.toString()] ?: 0) < it.updatedAt }
        val items = (a.listItems + b.listItems).groupBy { Triple(it.listId, it.chatId, it.messageId) }.map { (_, v) -> v.maxBy { it.updatedAt } }
            .filter { (tombAt["list_item" to "${it.listId}:${it.chatId}:${it.messageId}"] ?: 0) < it.updatedAt }
        val marks = (a.bookmarks + b.bookmarks).distinctBy { Triple(it.chatId, it.messageId, it.positionMs) }
            .filter { (tombAt["bookmark" to "${it.chatId}:${it.messageId}:${it.positionMs}"] ?: 0) < it.createdAt }
        return SyncPayload(1, a.deviceId, maxOf(a.updatedAt, b.updatedAt), watch, lists, items, marks, tomb)
    }

    fun encode(p: SyncPayload): ByteArray {
        val o = JSONObject().put("version", p.version).put("deviceId", p.deviceId).put("updatedAt", p.updatedAt)
        o.put("watch", JSONArray(p.watch.map { JSONObject().put("c", it.chatId).put("m", it.messageId).put("k", it.mediaKey).put("p", it.positionMs).put("d", it.durationMs ?: -1).put("x", it.completed).put("u", it.updatedAt) }))
        o.put("lists", JSONArray(p.lists.map { JSONObject().put("id", it.id).put("n", it.name).put("k", it.kind).put("u", it.updatedAt) }))
        o.put("listItems", JSONArray(p.listItems.map { JSONObject().put("l", it.listId).put("c", it.chatId).put("m", it.messageId).put("k", it.mediaKey).put("p", it.position).put("u", it.updatedAt) }))
        o.put("bookmarks", JSONArray(p.bookmarks.map { JSONObject().put("c", it.chatId).put("m", it.messageId).put("k", it.mediaKey).put("p", it.positionMs).put("n", it.label).put("t", it.createdAt) }))
        o.put("tombstones", JSONArray(p.tombstones.map { JSONObject().put("e", it.entity).put("k", it.key).put("t", it.deletedAt) }))
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(o.toString().toByteArray()) }
        return bos.toByteArray()
    }

    fun decode(bytes: ByteArray): SyncPayload {
        val text = GZIPInputStream(ByteArrayInputStream(bytes)).use { String(it.readBytes()) }
        val o = JSONObject(text)
        fun <T> JSONArray.map(f: (JSONObject) -> T) = (0 until length()).map { f(getJSONObject(it)) }
        return SyncPayload(
            o.getInt("version"), o.getString("deviceId"), o.getLong("updatedAt"),
            o.getJSONArray("watch").map { SyncWatch(it.getLong("c"), it.getLong("m"), it.getString("k"), it.getLong("p"), it.getLong("d").takeIf { d -> d >= 0 }, it.getBoolean("x"), it.getLong("u")) },
            o.getJSONArray("lists").map { SyncList(it.getLong("id"), it.getString("n"), it.getString("k"), it.getLong("u")) },
            o.getJSONArray("listItems").map { SyncListItem(it.getLong("l"), it.getLong("c"), it.getLong("m"), it.getString("k"), it.getInt("p"), it.getLong("u")) },
            o.getJSONArray("bookmarks").map { SyncBookmark(it.getLong("c"), it.getLong("m"), it.getString("k"), it.getLong("p"), it.getString("n"), it.getLong("t")) },
            o.getJSONArray("tombstones").map { SyncTombstone(it.getString("e"), it.getString("k"), it.getLong("t")) },
        )
    }
}
