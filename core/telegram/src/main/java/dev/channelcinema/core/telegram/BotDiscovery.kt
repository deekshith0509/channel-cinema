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

            // /mybots — BotFather replies with an inline keyboard listing the user's bots
            val mybotsMsgId = sendText(botFatherId, "/mybots")
            // Wait for the reply: a new incoming message after mybotsMsgId
            val listMsg = pollForNewMessage(botFatherId, afterMsgId = mybotsMsgId)
            val botButtons = inlineButtons(listMsg)
            if (botButtons.isEmpty()) return@withTimeout emptyList()

            botButtons.mapNotNull { btn ->
                val callbackData = (btn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data
                    ?: return@mapNotNull null

                // Click the bot's button — BotFather sends a new message with its management menu
                td.send(TdApi.GetCallbackQueryAnswer(
                    botFatherId, listMsg.id,
                    TdApi.CallbackQueryPayloadData(callbackData),
                ))
                // BotFather may send a new message OR edit the existing one; handle both
                val menuMsg = pollForBotFatherChange(botFatherId, refMsgId = listMsg.id, oldButtons = inlineButtons(listMsg))

                val tokenBtn = inlineButtons(menuMsg)
                    .firstOrNull { it.text.contains("token", ignoreCase = true) || it.text.contains("API", ignoreCase = true) }
                    ?: return@mapNotNull null
                val tokenCallbackData = (tokenBtn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data
                    ?: return@mapNotNull null

                // Click "API Token" — BotFather sends a new message with the raw token
                td.send(TdApi.GetCallbackQueryAnswer(
                    botFatherId, menuMsg.id,
                    TdApi.CallbackQueryPayloadData(tokenCallbackData),
                ))
                val tokenMsg = pollForNewMessage(botFatherId, afterMsgId = menuMsg.id)
                val token = tokenRegex.find(messageText(tokenMsg)) ?: return@mapNotNull null

                DiscoveredBot(username = btn.text.trimStart('@'), token = token.value)
            }
        }

    // ── internals ──────────────────────────────────────────────────────────────

    private suspend fun sendText(chatId: Long, text: String): Long =
        td.send(TdApi.SendMessage(
            chatId, null, null, null, null,
            TdApi.InputMessageText(TdApi.FormattedText(text, emptyArray<TdApi.TextEntity>()), null, false),
        )).id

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
        while (true) {
            // fromMessageId=0 returns the most recent messages; onlyLocal=false forces network fetch
            val msgs = td.send(TdApi.GetChatHistory(chatId, 0, 0, 10, false)).messages ?: emptyArray()
            val reply = msgs.filter { !it.isOutgoing && it.id > afterMsgId }.maxByOrNull { it.id }
            if (reply != null) return@withTimeout reply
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
            val msgs = td.send(TdApi.GetChatHistory(chatId, 0, 0, 10, false)).messages ?: emptyArray()
            // Case (a): new message
            val newer = msgs.filter { !it.isOutgoing && it.id > refMsgId }.maxByOrNull { it.id }
            if (newer != null) return@withTimeout newer
            // Case (b): refMsg was edited — buttons changed
            val current = msgs.firstOrNull { it.id == refMsgId }
            if (current != null) {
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
