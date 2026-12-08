package dev.channelcinema.core.telegram

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi

/** One bot the user owns, discovered via BotFather. */
data class DiscoveredBot(val username: String, val token: String)

/**
 * Discovers all bots owned by the signed-in user by automating a conversation with @BotFather:
 *   /mybots → bot list keyboard → per-bot "API Token" button → token parsed from reply.
 *
 * The whole operation is bounded by [timeoutMs] (default 60 s).  Callers should run this on
 * a background dispatcher; it makes several sequential TDLib calls with short waits.
 */
class BotDiscovery(private val td: TdGateway) {

    private val tokenRegex = Regex("""\d{6,12}:[A-Za-z0-9_-]{35,}""")

    suspend fun discover(timeoutMs: Long = 60_000L): List<DiscoveredBot> =
        withTimeout(timeoutMs) {
            val botFatherId = td.send(TdApi.SearchPublicChat("botfather")).id

            // /mybots — BotFather replies with an inline keyboard listing the user's bots
            val mybotsMsgId = sendText(botFatherId, "/mybots")
            val listMsg = waitForBotFatherReply(botFatherId, afterMsgId = mybotsMsgId)
            val botButtons = inlineButtons(listMsg)
            if (botButtons.isEmpty()) return@withTimeout emptyList()

            botButtons.mapNotNull { btn ->
                val callbackData = (btn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data
                    ?: return@mapNotNull null
                // Click the button — BotFather replies with the per-bot management menu
                td.send(TdApi.GetCallbackQueryAnswer(
                    botFatherId, listMsg.id,
                    TdApi.CallbackQueryPayloadData(callbackData),
                ))
                val menuMsg = waitForBotFatherReply(botFatherId, afterMsgId = listMsg.id)
                val tokenBtn = inlineButtons(menuMsg).firstOrNull { it.text.contains("token", ignoreCase = true) || it.text.contains("API", ignoreCase = true) }
                    ?: return@mapNotNull null
                val tokenCallbackData = (tokenBtn.type as? TdApi.InlineKeyboardButtonTypeCallback)?.data
                    ?: return@mapNotNull null
                td.send(TdApi.GetCallbackQueryAnswer(
                    botFatherId, menuMsg.id,
                    TdApi.CallbackQueryPayloadData(tokenCallbackData),
                ))
                val tokenMsg = waitForBotFatherReply(botFatherId, afterMsgId = menuMsg.id)
                val token = tokenRegex.find(messageText(tokenMsg)) ?: return@mapNotNull null
                // Bot username is the button label, strip leading "@"
                val username = btn.text.trimStart('@')
                DiscoveredBot(username, token.value)
            }
        }

    private suspend fun sendText(chatId: Long, text: String): Long {
        val msg = td.send(TdApi.SendMessage(
            chatId, null, null, null, null,
            TdApi.InputMessageText(TdApi.FormattedText(text, emptyArray<TdApi.TextEntity>()), null, false),
        ))
        return msg.id
    }

    private suspend fun waitForBotFatherReply(chatId: Long, afterMsgId: Long): TdApi.Message =
        withTimeout(15_000L) {
            td.updates.first { update ->
                update is TdApi.UpdateNewMessage &&
                    update.message.chatId == chatId &&
                    update.message.id > afterMsgId &&
                    update.message.isOutgoing.not()
            }.let { (it as TdApi.UpdateNewMessage).message }
        }

    private fun inlineButtons(msg: TdApi.Message): List<TdApi.InlineKeyboardButton> {
        val markup = msg.replyMarkup as? TdApi.ReplyMarkupInlineKeyboard ?: return emptyList()
        return markup.rows.flatMap { it.toList() }
    }

    private fun messageText(msg: TdApi.Message): String =
        ((msg.content as? TdApi.MessageText)?.text?.text) ?: ""
}
