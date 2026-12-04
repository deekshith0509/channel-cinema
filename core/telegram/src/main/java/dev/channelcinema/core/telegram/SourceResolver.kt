package dev.channelcinema.core.telegram

import dev.channelcinema.core.model.SourceType
import dev.channelcinema.core.model.TdException
import org.drinkless.tdlib.TdApi

sealed interface LinkResult {
    data class ChatFound(val info: ChatInfo, val preview: Boolean) : LinkResult
    data class Invite(val link: String, val title: String, val memberCount: Int, val isPublic: Boolean) : LinkResult
    data class Post(val chatId: Long, val messageId: Long) : LinkResult
    data class Error(val message: String) : LinkResult
}

/** Add-by-username/link/invite flows (§5.5). Joining only ever happens through [join]. */
class SourceResolver(private val gateway: TdGateway, private val cache: ChatCache) {
    suspend fun resolve(input: String): LinkResult {
        val s = input.trim()
        return try {
            when {
                Regex("""(https?://)?t\.me/(\+|joinchat/).+""").containsMatchIn(s) -> {
                    val link = if (s.startsWith("http")) s else "https://$s"
                    val i = gateway.send(TdApi.CheckChatInviteLink(link))
                    LinkResult.Invite(link, i.title.orEmpty(), i.memberCount, i.isPublic)
                }
                Regex("""t\.me/(c/\d+|[A-Za-z0-9_]{4,})/\d+""").containsMatchIn(s) -> {
                    val info = gateway.send(TdApi.GetMessageLinkInfo(if (s.startsWith("http")) s else "https://$s"))
                    val m = info.message ?: return LinkResult.Error("That post isn't available to you.")
                    LinkResult.Post(info.chatId, m.id)
                }
                else -> {
                    val name = s.removePrefix("@").substringAfter("t.me/").substringBefore('/').substringBefore('?')
                    val chat = gateway.send(TdApi.SearchPublicChat(name))
                    cache.onUpdate(TdApi.UpdateNewChat(chat))
                    LinkResult.ChatFound(cache.info(chat), preview = true)
                }
            }
        } catch (e: TdException) {
            LinkResult.Error(e.message)
        }
    }

    suspend fun join(link: String): Long = gateway.send(TdApi.JoinChatByInviteLink(link)).let { r ->
        (r as? TdApi.Chat)?.id ?: 0L
    }

    suspend fun forumTopics(chatId: Long): List<Pair<Int, String>> =
        gateway.read(TdApi.GetForumTopics(chatId, "", 0, false, false, 0, 0, 0, 100)).topics.orEmpty().map { it.info.forumTopicId to it.info.name }

    suspend fun savedChatId(): Long = gateway.send(TdApi.CreatePrivateChat(gateway.send(TdApi.GetMe()).id, false)).id

    fun typeOf(info: ChatInfo): SourceType = info.type
}
