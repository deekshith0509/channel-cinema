package dev.channelcinema.core.telegram

import dev.channelcinema.core.model.SourceType
import dev.channelcinema.core.model.TdException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.drinkless.tdlib.TdApi

data class ChatInfo(
    val id: Long,
    val title: String,
    val type: SourceType,
    val isForum: Boolean,
    val username: String?,
    val hasProtectedContent: Boolean,
    val photoFileId: Int,
    val order: Long,
    val accessLost: Boolean,
)

/** Holds the parts of TDLib's chat state the app needs (§5.1). */
class ChatCache(private val myUserId: () -> Long) {
    private val chats = HashMap<Long, TdApi.Chat>()
    private val supergroups = HashMap<Long, TdApi.Supergroup>()
    private val basicGroups = HashMap<Long, TdApi.BasicGroup>()
    private val _list = MutableStateFlow<List<ChatInfo>>(emptyList())
    val list: StateFlow<List<ChatInfo>> = _list

    @Synchronized
    fun onUpdate(u: TdApi.Update) {
        when (u) {
            is TdApi.UpdateNewChat -> chats[u.chat.id] = u.chat
            is TdApi.UpdateChatTitle -> chats[u.chatId]?.title = u.title
            is TdApi.UpdateChatPhoto -> chats[u.chatId]?.photo = u.photo
            is TdApi.UpdateChatHasProtectedContent -> chats[u.chatId]?.hasProtectedContent = u.hasProtectedContent
            is TdApi.UpdateChatPosition -> chats[u.chatId]?.let { c ->
                val others = c.positions.orEmpty().filter { it.list.constructor != u.position.list.constructor }
                c.positions = (others + u.position).filter { it.order != 0L }.toTypedArray()
            }
            is TdApi.UpdateSupergroup -> supergroups[u.supergroup.id] = u.supergroup
            is TdApi.UpdateBasicGroup -> basicGroups[u.basicGroup.id] = u.basicGroup
            else -> return
        }
        publish()
    }

    fun chat(id: Long): TdApi.Chat? = synchronized(this) { chats[id] }
    fun supergroup(id: Long): TdApi.Supergroup? = synchronized(this) { supergroups[id] }

    fun info(c: TdApi.Chat): ChatInfo {
        val t = c.type
        val me = myUserId()
        var lost = false
        val type = when (t) {
            is TdApi.ChatTypeSupergroup -> {
                val sg = supergroups[t.supergroupId]
                lost = sg?.status is TdApi.ChatMemberStatusLeft || sg?.status is TdApi.ChatMemberStatusBanned
                if (t.isChannel) SourceType.CHANNEL else SourceType.GROUP
            }
            is TdApi.ChatTypeBasicGroup -> {
                val bg = basicGroups[t.basicGroupId]
                lost = bg?.status is TdApi.ChatMemberStatusLeft || bg?.status is TdApi.ChatMemberStatusBanned
                SourceType.GROUP
            }
            is TdApi.ChatTypePrivate -> if (t.userId == me) SourceType.SAVED else SourceType.PRIVATE
            else -> SourceType.PRIVATE
        }
        val sg = (t as? TdApi.ChatTypeSupergroup)?.let { supergroups[it.supergroupId] }
        return ChatInfo(
            c.id, if (type == SourceType.SAVED) "Saved Messages" else c.title, type, sg?.isForum == true,
            sg?.usernames?.activeUsernames?.firstOrNull(), c.hasProtectedContent, c.photo?.small?.id ?: 0,
            c.positions.orEmpty().firstOrNull { it.list is TdApi.ChatListMain }?.order ?: 0L, lost,
        )
    }

    private fun publish() {
        _list.value = chats.values.filter { it.type !is TdApi.ChatTypeSecret }.map { info(it) }.sortedByDescending { it.order }
    }

    /** Pages the main list until TDLib answers 404 ("no more chats"). */
    suspend fun loadAll(gateway: TdGateway, list: TdApi.ChatList = TdApi.ChatListMain()) {
        while (true) {
            try {
                gateway.send(TdApi.LoadChats(list, 100))
            } catch (e: TdException) {
                if (e.code == 404) break
                throw e
            }
        }
    }
}
