package dev.channelcinema.core.telegram

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi

/** One bot the user owns, discovered via BotFather. */
data class DiscoveredBot(val username: String, val token: String)

/**
 * Discovers all bots owned by the signed-in user by automating a @BotFather conversation.
 *
 * BotFather navigates by EDITING a single message in place, so a bot button's callback data is only
 * valid while that message still shows the bot list — once you drill into one bot, the message is
 * edited and the other buttons' callback data returns DATA_INVALID. We therefore re-issue `/token`
 * for every bot so each click acts on a fresh list message.
 *
 * Mechanism: subscribe to the live [TdGateway.updates] flow BEFORE sending (onSubscription — not
 * onStart — guarantees registration on the replay=0 SharedFlow), funnel BotFather updates into an
 * unlimited channel, and re-read authoritative content with GetMessage. GetChatHistory polling was
 * unreliable (replies never surfaced even after OpenChat), hence the push stream.
 */
class BotDiscovery(private val td: TdGateway) {

    private val tokenRegex = Regex("""\d{6,12}:[A-Za-z0-9_-]{35,}""")

    suspend fun discover(timeoutMs: Long = 120_000L): List<DiscoveredBot> = withTimeout(timeoutMs) {
        coroutineScope {
            android.util.Log.e(TAG, "discover() start")
            val botFatherId = td.send(TdApi.SearchPublicChat("botfather")).id
            android.util.Log.e(TAG, "botFatherId=$botFatherId")

            val events = Channel<Long>(Channel.UNLIMITED)
            val subscribed = CompletableDeferred<Unit>()
            val collector = launch {
                td.updates.onSubscription { subscribed.complete(Unit) }.collect { u ->
                    when (u) {
                        is TdApi.UpdateNewMessage ->
                            if (u.message.chatId == botFatherId && !u.message.isOutgoing) events.trySend(u.message.id)
                        is TdApi.UpdateMessageEdited -> if (u.chatId == botFatherId) events.trySend(u.messageId)
                        is TdApi.UpdateMessageContent -> if (u.chatId == botFatherId) events.trySend(u.messageId)
                        else -> {}
                    }
                }
            }
            try {
                subscribed.await()
                td.send(TdApi.OpenChat(botFatherId))
                android.util.Log.e(TAG, "subscribed + chat open")

                // Enumerate bot usernames from a first /token list.
                val usernames = tokenBotList(botFatherId, events)
                android.util.Log.e(TAG, "bots=$usernames")

                usernames.mapNotNull { username ->
                    runCatching { tokenForBot(botFatherId, events, username) }
                        .onFailure { android.util.Log.e(TAG, "token failed for $username: ${it.message}") }
                        .getOrNull()
                        ?.let { DiscoveredBot(username.trimStart('@'), it) }
                }
            } finally {
                collector.cancel()
                runCatching { td.send(TdApi.CloseChat(botFatherId)) }
            }
        }
    }

    // ── internals ──────────────────────────────────────────────────────────────

    /** Sends /token and returns the bot-button labels (usernames) from the fresh list message. */
    private suspend fun tokenBotList(chatId: Long, events: Channel<Long>): List<String> {
        val cmdId = sendText(chatId, "/token")
        val list = awaitMessage(events, chatId) { it.id > cmdId && inlineButtons(it).isNotEmpty() }
        return inlineButtons(list).map { it.text }
    }

    /** Re-sends /token, clicks the button whose label equals [username], and parses the token reply. */
    private suspend fun tokenForBot(chatId: Long, events: Channel<Long>, username: String): String? {
        val cmdId = sendText(chatId, "/token")
        val list = awaitMessage(events, chatId) { it.id > cmdId && inlineButtons(it).any { b -> b.text == username } }
        val btn = inlineButtons(list).first { it.text == username }
        val cbData = (btn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data ?: return null
        android.util.Log.e(TAG, "click $username on msg=${list.id}")
        td.send(TdApi.GetCallbackQueryAnswer(chatId, list.id, TdApi.CallbackQueryPayloadData(cbData)))
        // Token arrives as an in-place edit of the list message (or a new message); match on content.
        val tokenMsg = awaitMessage(events, chatId) { it.id >= list.id && tokenRegex.containsMatchIn(messageText(it)) }
        return tokenRegex.find(messageText(tokenMsg))?.value
    }

    private suspend fun sendText(chatId: Long, text: String): Long {
        val msg = td.send(TdApi.SendMessage(
            chatId, null, null, null, null,
            TdApi.InputMessageText(TdApi.FormattedText(text, emptyArray<TdApi.TextEntity>()), null, false),
        ))
        android.util.Log.e(TAG, "sent '$text' id=${msg.id}")
        return msg.id
    }

    /**
     * Waits for a BotFather message (id delivered via [events]) whose authoritative state —
     * re-read with GetMessage — satisfies [predicate]. Non-matching events are discarded.
     */
    private suspend fun awaitMessage(
        events: Channel<Long>,
        chatId: Long,
        stepTimeoutMs: Long = 20_000L,
        predicate: (TdApi.Message) -> Boolean,
    ): TdApi.Message = withTimeout(stepTimeoutMs) {
        while (true) {
            val id = events.receive()
            val msg = runCatching { td.send(TdApi.GetMessage(chatId, id)) }.getOrNull() ?: continue
            if (!msg.isOutgoing && predicate(msg)) return@withTimeout msg
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private fun inlineButtons(msg: TdApi.Message): List<TdApi.InlineKeyboardButton> =
        (msg.replyMarkup as? TdApi.ReplyMarkupInlineKeyboard)?.rows?.flatMap { it.toList() } ?: emptyList()

    private fun messageText(msg: TdApi.Message): String =
        (msg.content as? TdApi.MessageText)?.text?.text ?: ""

    private companion object { const val TAG = "BotDiscovery" }
}
