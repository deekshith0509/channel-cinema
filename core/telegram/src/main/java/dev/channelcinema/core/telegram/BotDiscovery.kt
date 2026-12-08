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
 * Discovers all bots owned by the signed-in user by automating a @BotFather conversation:
 *   /mybots → bot list keyboard → per-bot "API Token" → token parsed from the reply.
 *
 * Mechanism: we subscribe to the live [TdGateway.updates] flow BEFORE sending anything, using
 * onSubscription (not onStart — onStart runs before the subscriber is actually registered on a
 * replay=0 SharedFlow, so the race survives). BotFather updates are funnelled into an unlimited
 * channel; the conversation body consumes from the channel and re-reads authoritative content with
 * GetMessage. GetChatHistory polling was unreliable here — BotFather replies never surfaced in the
 * local history even after OpenChat, which is why this uses the push stream instead.
 */
class BotDiscovery(private val td: TdGateway) {

    private val tokenRegex = Regex("""\d{6,12}:[A-Za-z0-9_-]{35,}""")

    suspend fun discover(timeoutMs: Long = 60_000L): List<DiscoveredBot> = withTimeout(timeoutMs) {
        coroutineScope {
            android.util.Log.e(TAG, "discover() start")
            val botFatherId = td.send(TdApi.SearchPublicChat("botfather")).id
            android.util.Log.e(TAG, "botFatherId=$botFatherId")

            // Changed/new message ids for the BotFather chat, pushed from the live update stream.
            val events = Channel<Long>(Channel.UNLIMITED)
            val subscribed = CompletableDeferred<Unit>()
            val collector = launch {
                td.updates.onSubscription { subscribed.complete(Unit) }.collect { u ->
                    when (u) {
                        is TdApi.UpdateNewMessage ->
                            if (u.message.chatId == botFatherId && !u.message.isOutgoing) events.trySend(u.message.id)
                        is TdApi.UpdateMessageEdited ->
                            if (u.chatId == botFatherId) events.trySend(u.messageId)
                        is TdApi.UpdateMessageContent ->
                            if (u.chatId == botFatherId) events.trySend(u.messageId)
                        else -> {}
                    }
                }
            }
            try {
                subscribed.await()
                // OpenChat so TDLib actively syncs and delivers updates for this chat.
                td.send(TdApi.OpenChat(botFatherId))
                android.util.Log.e(TAG, "subscribed + chat open; sending /mybots")

                val mybotsId = sendText(botFatherId, "/mybots")
                val listMsg = awaitMessage(events, botFatherId, stepTimeoutMs = 20_000L) { msg ->
                    msg.id > mybotsId && inlineButtons(msg).isNotEmpty()
                }
                val botButtons = inlineButtons(listMsg)
                android.util.Log.e(TAG, "bot list buttons=${botButtons.map { it.text }}")
                if (botButtons.isEmpty()) return@coroutineScope emptyList()

                botButtons.mapNotNull { btn ->
                    val botCbData = (btn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data
                        ?: return@mapNotNull null
                    val oldMenu = inlineButtons(listMsg).map { it.text }.toSet()
                    android.util.Log.e(TAG, "click bot '${btn.text}'")
                    td.send(TdApi.GetCallbackQueryAnswer(botFatherId, listMsg.id, TdApi.CallbackQueryPayloadData(botCbData)))

                    // Menu may arrive as a new message OR an in-place edit of the list message.
                    val menuMsg = awaitMessage(events, botFatherId, stepTimeoutMs = 20_000L) { msg ->
                        val b = inlineButtons(msg)
                        b.isNotEmpty() && (msg.id > listMsg.id || b.map { it.text }.toSet() != oldMenu)
                    }
                    val tokenBtn = inlineButtons(menuMsg).firstOrNull {
                        it.text.contains("token", ignoreCase = true) || it.text.contains("API", ignoreCase = true)
                    } ?: return@mapNotNull null
                    val tokenCbData = (tokenBtn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data
                        ?: return@mapNotNull null
                    android.util.Log.e(TAG, "click token '${tokenBtn.text}' on msg=${menuMsg.id}")
                    td.send(TdApi.GetCallbackQueryAnswer(botFatherId, menuMsg.id, TdApi.CallbackQueryPayloadData(tokenCbData)))

                    // Token arrives as a new message OR an in-place edit of the menu message text.
                    val tokenMsg = awaitMessage(events, botFatherId, stepTimeoutMs = 20_000L) { msg ->
                        (msg.id >= menuMsg.id) && tokenRegex.containsMatchIn(messageText(msg))
                    }
                    val token = tokenRegex.find(messageText(tokenMsg))?.value ?: return@mapNotNull null
                    android.util.Log.e(TAG, "token found for @${btn.text.trimStart('@')}")
                    DiscoveredBot(username = btn.text.trimStart('@'), token = token)
                }
            } finally {
                collector.cancel()
                runCatching { td.send(TdApi.CloseChat(botFatherId)) }
            }
        }
    }

    // ── internals ──────────────────────────────────────────────────────────────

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
        stepTimeoutMs: Long,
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
