package dev.channelcinema.core.telegram

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi

/** One bot the user owns, discovered via BotFather. */
data class DiscoveredBot(val username: String, val token: String)

/**
 * Discovers all bots owned by the signed-in user by automating a conversation with @BotFather:
 *   /mybots → bot list keyboard → per-bot "API Token" button → token parsed from reply.
 *
 * Uses GetChatHistory polling (not updates flow) so there is no subscribe-before-send race.
 * The TdClient SharedFlow has replay=0; a fast BotFather reply can arrive and be missed before
 * updates.first() starts collecting. GetChatHistory always reflects the current chat state.
 */
class BotDiscovery(private val td: TdGateway) {

    private val tokenRegex = Regex("""\d{6,12}:[A-Za-z0-9_-]{35,}""")

    suspend fun discover(timeoutMs: Long = 60_000L): List<DiscoveredBot> =
        withTimeout(timeoutMs) {
            val botFatherId = td.send(TdApi.SearchPublicChat("botfather")).id
            android.util.Log.d("BotDiscovery", "BotFather chatId=$botFatherId")
            // OpenChat tells TDLib to actively sync this chat so incoming messages land in local DB.
            // Without it GetChatHistory only sees stale cached data and new replies never appear.
            td.send(TdApi.OpenChat(botFatherId))
            try {
                val mybotsMsgId = sendText(botFatherId, "/mybots")
                val listMsg = pollForNewMessage(botFatherId, afterMsgId = mybotsMsgId)
                val botButtons = inlineButtons(listMsg)
                android.util.Log.d("BotDiscovery", "listMsg=${listMsg.id} buttons=${botButtons.map { it.text }}")
                if (botButtons.isEmpty()) return@withTimeout emptyList()

                botButtons.mapNotNull { btn ->
                    val callbackData = (btn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data
                        ?: return@mapNotNull null
                    android.util.Log.d("BotDiscovery", "clicking bot button '${btn.text}'")
                    td.send(TdApi.GetCallbackQueryAnswer(
                        botFatherId, listMsg.id,
                        TdApi.CallbackQueryPayloadData(callbackData),
                    ))
                    val menuMsg = pollForBotFatherChange(botFatherId, refMsgId = listMsg.id, oldButtons = inlineButtons(listMsg))
                    android.util.Log.d("BotDiscovery", "menuMsg=${menuMsg.id} buttons=${inlineButtons(menuMsg).map { it.text }}")

                    val tokenBtn = inlineButtons(menuMsg)
                        .firstOrNull { it.text.contains("token", ignoreCase = true) || it.text.contains("API", ignoreCase = true) }
                        ?: return@mapNotNull null
                    val tokenCallbackData = (tokenBtn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data
                        ?: return@mapNotNull null
                    android.util.Log.d("BotDiscovery", "clicking token button '${tokenBtn.text}'")
                    td.send(TdApi.GetCallbackQueryAnswer(
                        botFatherId, menuMsg.id,
                        TdApi.CallbackQueryPayloadData(tokenCallbackData),
                    ))
                    val tokenMsg = pollForNewMessage(botFatherId, afterMsgId = menuMsg.id)
                    val token = tokenRegex.find(messageText(tokenMsg)) ?: return@mapNotNull null
                    android.util.Log.d("BotDiscovery", "found token for @${btn.text.trimStart('@')}")

                    DiscoveredBot(username = btn.text.trimStart('@'), token = token.value)
                }
            } finally {
                runCatching { td.send(TdApi.CloseChat(botFatherId)) }
            }
        }

    // ── internals ──────────────────────────────────────────────────────────────

    private suspend fun sendText(chatId: Long, text: String): Long {
        android.util.Log.d("BotDiscovery", "sending '$text' to chat $chatId")
        val msg = td.send(TdApi.SendMessage(
            chatId, null, null, null, null,
            TdApi.InputMessageText(TdApi.FormattedText(text, emptyArray<TdApi.TextEntity>()), null, false),
        ))
        android.util.Log.d("BotDiscovery", "sent msgId=${msg.id}")
        return msg.id
    }

    /**
     * Polls GetChatHistory until there is an incoming message with id > [afterMsgId].
     * Race-free: reads current chat state, never depends on update ordering.
     */
    private suspend fun pollForNewMessage(
        chatId: Long,
        afterMsgId: Long,
        timeoutMs: Long = 15_000L,
        pollMs: Long = 300L,
    ): TdApi.Message = withTimeout(timeoutMs) {
        var attempt = 0
        while (true) {
            val msgs = td.send(TdApi.GetChatHistory(chatId, 0, 0, 10, false)).messages ?: emptyArray()
            val ids = msgs.map { "${if (it.isOutgoing) "out" else "in"}:${it.id}" }
            android.util.Log.d("BotDiscovery", "poll attempt=$attempt afterMsgId=$afterMsgId msgs=${ids}")
            val reply = msgs.filter { !it.isOutgoing && it.id > afterMsgId }.maxByOrNull { it.id }
            if (reply != null) return@withTimeout reply
            attempt++
            delay(pollMs)
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    /**
     * Waits for BotFather to respond to a callback query.  BotFather may:
     *   (a) send a NEW message  — id > refMsgId
     *   (b) EDIT the ref message — same id, different keyboard buttons
     * We detect both.
     */
    private suspend fun pollForBotFatherChange(
        chatId: Long,
        refMsgId: Long,
        oldButtons: List<TdApi.InlineKeyboardButton>,
        timeoutMs: Long = 15_000L,
        pollMs: Long = 300L,
    ): TdApi.Message = withTimeout(timeoutMs) {
        val oldTexts = oldButtons.map { it.text }.toSet()
        while (true) {
            // Case (a): new message arrived after refMsgId
            val msgs = td.send(TdApi.GetChatHistory(chatId, 0, 0, 10, false)).messages ?: emptyArray()
            val newer = msgs.filter { !it.isOutgoing && it.id > refMsgId }.maxByOrNull { it.id }
            if (newer != null) return@withTimeout newer
            // Case (b): BotFather edited refMsg in-place (management menu replaces bot list).
            // GetMessage fetches the current local copy, which TDLib updates on UpdateMessageEdited.
            val current = runCatching { td.send(TdApi.GetMessage(chatId, refMsgId)) }.getOrNull()
            if (current != null && !current.isOutgoing) {
                val newTexts = inlineButtons(current).map { it.text }.toSet()
                if (newTexts != oldTexts && newTexts.isNotEmpty()) return@withTimeout current
            }
            delay(pollMs)
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private fun inlineButtons(msg: TdApi.Message): List<TdApi.InlineKeyboardButton> =
        (msg.replyMarkup as? TdApi.ReplyMarkupInlineKeyboard)?.rows?.flatMap { it.toList() } ?: emptyList()

    private fun messageText(msg: TdApi.Message): String =
        (msg.content as? TdApi.MessageText)?.text?.text ?: ""
}
