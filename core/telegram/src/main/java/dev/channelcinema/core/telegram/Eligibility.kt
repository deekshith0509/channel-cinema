package dev.channelcinema.core.telegram

import dev.channelcinema.core.model.BlockReason
import dev.channelcinema.core.model.Eligibility
import dev.channelcinema.core.model.MediaRules
import dev.channelcinema.core.model.TdException
import dev.channelcinema.core.model.VideoItem
import org.drinkless.tdlib.TdApi

data class EligibilityResult(
    val eligibility: Eligibility,
    val classified: ClassifiedMessage?,
    val mediaReplaced: Boolean,
)

/** Runs before every session, including resume and Next Up (§6.5). Fails closed. */
class EligibilityChecker(
    private val gateway: TdGateway,
    private val options: () -> ClassifyOptions = { ClassifyOptions() },
) {
    suspend fun check(item: VideoItem): EligibilityResult {
        val message = try {
            gateway.send(TdApi.GetMessage(item.chatId, item.messageId))
        } catch (e: TdException) {
            return blocked(item, if (e.code == 404 || e.message.contains("Message not found", true)) BlockReason.DELETED else BlockReason.ACCESS_LOST)
        }

        val chat = runCatching { gateway.send(TdApi.GetChat(item.chatId)) }.getOrNull()
        val chatProtected = chat?.hasProtectedContent == true

        val classified = MessageClassifier.classify(item.accountId, message, chatProtected, options())
        if (classified == null) {
            val secret = message.selfDestructType != null || (message.content as? TdApi.MessageVideo)?.isSecret == true
            return blocked(item, if (secret) BlockReason.SECRET else BlockReason.DELETED)
        }
        val replaced = classified.item.mediaKey != item.mediaKey

        val props = runCatching { gateway.send(TdApi.GetMessageProperties(item.chatId, item.messageId)) }.getOrNull()
        val propertiesFailed = props == null
        val isProtected = classified.item.isProtected || props == null || !props.canBeSaved ||
            props.hasProtectedContentByCurrentUser || props.hasProtectedContentByOtherUser || chatProtected
        val ads = props?.canGetVideoAdvertisements == true

        val restriction = message.restrictionInfo?.restrictionReason?.takeIf { it.isNotBlank() }
        val file = classified.file
        val downloadable = file.local?.canBeDownloaded == true || file.local?.isDownloadingCompleted == true
        val length = file.size

        val block: BlockReason? = when {
            restriction != null -> BlockReason.RESTRICTED
            !downloadable -> BlockReason.NOT_DOWNLOADABLE
            length <= 0 -> BlockReason.UNKNOWN_SIZE
            else -> null
        }
        val externalBlock = block ?: when {
            propertiesFailed -> BlockReason.PROPERTIES_FAILED
            isProtected -> BlockReason.PROTECTED
            else -> null
        }
        val e = Eligibility(
            externalAllowed = externalBlock == null,
            inAppAllowed = block == null,
            fileId = file.id,
            length = length,
            mediaKey = classified.item.mediaKey,
            mimeType = MediaRules.mimeFor(classified.item.mimeType, classified.item.fileName.ifEmpty { "video.${classified.item.ext.ifEmpty { "mp4" }}" }),
            displayName = displayName(classified.item),
            adsAvailable = ads,
            isProtected = isProtected,
            blockReason = externalBlock,
            restrictionText = restriction,
        )
        return EligibilityResult(e, classified, replaced)
    }

    private fun blocked(item: VideoItem, reason: BlockReason) = EligibilityResult(
        Eligibility(false, false, 0, 0, item.mediaKey, item.mimeType, displayName(item), false, true, reason),
        null,
        false,
    )

    companion object {
        /** Always ends with the real extension, because players use it for type and subtitle matching. */
        fun displayName(item: VideoItem): String {
            val ext = item.ext.ifEmpty { "mp4" }
            val base = (item.fileName.takeIf { it.isNotBlank() }?.let { MediaRules.baseName(it) } ?: item.title)
                .replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().ifEmpty { "video" }.take(100)
            return "$base.$ext"
        }
    }
}
