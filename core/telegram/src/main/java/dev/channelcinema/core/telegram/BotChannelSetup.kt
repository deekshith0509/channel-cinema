package dev.channelcinema.core.telegram

import org.drinkless.tdlib.TdApi

/**
 * Automated, in-app provisioning for bot-accelerated streaming. Uses the user's own TDLib session
 * (via [TdGateway]) to:
 *  1. create a private broadcast channel that acts as the bot "cache channel" (the repo's log
 *     channel equivalent),
 *  2. promote each of the user's bots to administrator there (a bot can only `upload.getFile` a
 *     message it can see, and in a broadcast channel bots must be admins), and
 *  3. forward a target video into that channel on play, so the bot pool can fetch it in parallel.
 *
 * No server, no cloud: every call runs on-device against the user's session. Live behaviour must be
 * verified on a real account; constructors use field assignment so the code survives TdApi drift.
 */
class BotChannelSetup(private val gateway: TdGateway) {

    data class Bot(val username: String, val userId: Long)

    /** Creates the cache channel and returns its chat id. Caller persists the id. */
    suspend fun createCacheChannel(
        title: String = "Channel Cinema cache",
        description: String = "Stream cache for Channel Cinema. Do not delete or post here.",
    ): Long {
        val chat = gateway.send(
            TdApi.CreateNewSupergroupChat().apply {
                this.title = title
                isChannel = true
                this.description = description
            },
        )
        return chat.id
    }

    /**
     * Resolves a bot by @username to its user id. The public chat for a bot is a private chat whose
     * type carries the bot's user id.
     */
    suspend fun resolveBot(username: String): Bot {
        val handle = username.removePrefix("@")
        val chat = gateway.send(TdApi.SearchPublicChat().apply { this.username = handle })
        val userId = (chat.type as? TdApi.ChatTypePrivate)?.userId
            ?: error("@$handle is not a bot/user account")
        return Bot(handle, userId)
    }

    /** Promotes [bot] to administrator of [channelId]; in a broadcast channel this also adds it. */
    suspend fun promoteBotToAdmin(channelId: Long, bot: Bot) {
        gateway.send(
            TdApi.SetChatMemberStatus().apply {
                chatId = channelId
                memberId = TdApi.MessageSenderUser(bot.userId)
                status = TdApi.ChatMemberStatusAdministrator().apply {
                    canBeEdited = true
                    rights = TdApi.ChatAdministratorRights().apply {
                        // Bots only need PostMessages to serve upload.getFile requests.
                        // All other rights increase blast radius of a leaked token.
                        canPostMessages = true
                    }
                }
            },
        )
    }

    /** Resolves and promotes each bot; returns the resolved bots. Failures propagate per bot. */
    suspend fun addBots(channelId: Long, usernames: List<String>): List<Bot> =
        usernames.map { resolveBot(it).also { bot -> promoteBotToAdmin(channelId, bot) } }

    /**
     * Forwards [messageId] from [fromChatId] into the cache channel (true forward, server-side, no
     * re-upload) so the bot pool can read it. Returns the new message id in the cache channel.
     */
    suspend fun forwardForStreaming(cacheChannelId: Long, fromChatId: Long, messageId: Long): Long {
        val res = gateway.send(
            TdApi.ForwardMessages().apply {
                chatId = cacheChannelId
                this.fromChatId = fromChatId
                messageIds = longArrayOf(messageId)
                options = TdApi.MessageSendOptions()
                // sendCopy = true posts an anonymous copy, hiding "forwarded from" metadata.
                sendCopy = true
                removeCaption = false
            },
        )
        return res.messages.firstOrNull()?.id ?: error("forward returned no message")
    }
}
