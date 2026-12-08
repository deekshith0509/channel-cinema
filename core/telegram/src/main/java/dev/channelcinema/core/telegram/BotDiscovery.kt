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
 * Uses /mybots (not /token) because /mybots always creates a NEW message → triggers
 * UpdateNewMessage reliably regardless of TDLib's local message cache state. /token can EDIT
 * an existing message, which only triggers UpdateMessageEdited if the message is already cached —
 * unreliable after repeated runs where BotFather's last message is the stale bot list.
 *
 * DATA_INVALID avoidance: BotFather edits a single message in place. After clicking bot #N the
 * message changes, invalidating all other bots' callback data. Fix: re-send /mybots for every
 * bot so each click uses fresh callback data from a brand-new message.
 *
 * Mechanism: subscribe to the live [TdGateway.updates] flow BEFORE sending (onSubscription — not
 * onStart — guarantees registration on the replay=0 SharedFlow), funnel BotFather updates into an
 * unlimited channel, and re-read authoritative content with GetMessage.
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

                val usernames = mybotsList(botFatherId, events)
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

    /** Sends /mybots (creates a NEW message → UpdateNewMessage, cache-independent) and returns bot labels. */
    private suspend fun mybotsList(chatId: Long, events: Channel<Long>): List<String> {
        drain(events)
        sendText(chatId, "/mybots")
        val list = awaitMessage(events, chatId) { inlineButtons(it).isNotEmpty() }
        android.util.Log.e(TAG, "bot list buttons=${inlineButtons(list).map { it.text }}")
        return inlineButtons(list).map { it.text }
    }

    /**
     * Re-sends /mybots for [username] to get fresh callback data, clicks the bot button to open the
     * management menu, then clicks "API Token" to retrieve the token.
     */
    private suspend fun tokenForBot(chatId: Long, events: Channel<Long>, username: String): String? {
        // Fresh /mybots → new message → UpdateNewMessage (no cache dependency, avoids DATA_INVALID)
        drain(events)
        sendText(chatId, "/mybots")
        val list = awaitMessage(events, chatId) { inlineButtons(it).any { b -> b.text == username } }

        // Click the bot's button; BotFather EDITS the same message to show its management menu
        val botBtn = inlineButtons(list).first { it.text == username }
        val botCbData = (botBtn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data ?: return null
        drain(events)
        android.util.Log.e(TAG, "click $username on msg=${list.id}")
        td.send(TdApi.GetCallbackQueryAnswer(chatId, list.id, TdApi.CallbackQueryPayloadData(botCbData)))

        // list.id is now cached → UpdateMessageEdited will fire when BotFather edits it
        val mgmt = awaitMessage(events, chatId, stepTimeoutMs = 15_000L) {
            inlineButtons(it).any { b -> b.text.contains("API Token", ignoreCase = true) }
        }
        android.util.Log.e(TAG, "got mgmt menu for $username, buttons=${inlineButtons(mgmt).map { it.text }}")

        // Click "API Token"
        val tokenBtn = inlineButtons(mgmt).first { it.text.contains("API Token", ignoreCase = true) }
        val tokenCbData = (tokenBtn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data ?: return null
        drain(events)
        td.send(TdApi.GetCallbackQueryAnswer(chatId, mgmt.id, TdApi.CallbackQueryPayloadData(tokenCbData)))

        // Token arrives as a new message or an edit to mgmt message
        val tokenMsg = awaitMessage(events, chatId) { tokenRegex.containsMatchIn(messageText(it)) }
        android.util.Log.e(TAG, "got token for $username")
        return tokenRegex.find(messageText(tokenMsg))?.value
    }

    /** Discards any buffered events so the next [awaitMessage] only sees replies to the upcoming send. */
    private fun drain(events: Channel<Long>) {
        while (events.tryReceive().isSuccess) { /* discard */ }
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
