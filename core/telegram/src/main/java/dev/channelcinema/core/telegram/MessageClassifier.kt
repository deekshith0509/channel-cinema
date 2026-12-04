package dev.channelcinema.core.telegram

import dev.channelcinema.core.model.Confidence
import dev.channelcinema.core.model.MediaRules
import dev.channelcinema.core.model.VideoItem
import dev.channelcinema.core.model.VideoKind
import org.drinkless.tdlib.TdApi

/** A message that classified as a video, together with the TDLib objects playback needs. */
class ClassifiedMessage(
    val item: VideoItem,
    val file: TdApi.File,
    val alternatives: List<TdApi.AlternativeVideo> = emptyList(),
    val storyboards: List<TdApi.VideoStoryboard> = emptyList(),
)

data class ClassifyOptions(val includeAnimations: Boolean = false, val includeVideoNotes: Boolean = false)

object MessageClassifier {
    private const val MINITHUMB_MAX = 2048

    private val EXT_BY_MIME = mapOf(
        "video/mp4" to "mp4", "video/x-matroska" to "mkv", "video/webm" to "webm", "video/quicktime" to "mov",
        "video/x-msvideo" to "avi", "video/mp2t" to "ts", "video/x-ms-wmv" to "wmv", "video/x-flv" to "flv",
        "video/3gpp" to "3gp", "video/mpeg" to "mpg",
    )

    fun topicOf(m: TdApi.Message): Long = when (val t = m.topicId) {
        is TdApi.MessageTopicForum -> t.forumTopicId.toLong()
        is TdApi.MessageTopicThread -> t.messageThreadId
        else -> 0L
    }

    fun classify(accountId: Long, m: TdApi.Message, chatProtected: Boolean = false, opts: ClassifyOptions = ClassifyOptions()): ClassifiedMessage? {
        if (m.selfDestructType != null) return null
        val protectedItem = !m.canBeSaved || chatProtected
        return when (val c = m.content) {
            is TdApi.MessageVideo -> if (c.isSecret) null else fromVideo(accountId, m, c.video, c.caption, VideoKind.NATIVE, c.startTimestamp, c.hasSpoiler, protectedItem, c.alternativeVideos.orEmpty().toList(), c.storyboards.orEmpty().toList())
            is TdApi.MessageDocument -> fromDocument(accountId, m, c, protectedItem)
            is TdApi.MessagePaidMedia -> c.media.orEmpty().filterIsInstance<TdApi.PaidMediaVideo>().firstOrNull()
                ?.let { fromVideo(accountId, m, it.video, c.caption, VideoKind.PAID, it.startTimestamp, false, protectedItem, emptyList(), emptyList()) }
            is TdApi.MessageAnimation -> if (opts.includeAnimations && !c.isSecret) fromAnimation(accountId, m, c, protectedItem) else null
            is TdApi.MessageVideoNote -> if (opts.includeVideoNotes && !c.isSecret) fromVideoNote(accountId, m, c, protectedItem) else null
            else -> null
        }
    }

    private fun sizeOf(f: TdApi.File): Long = if (f.size > 0) f.size else f.expectedSize

    private fun extOf(fileName: String, mime: String): String =
        MediaRules.extensionOf(fileName).ifEmpty { EXT_BY_MIME[mime.lowercase()].orEmpty() }

    private fun fromVideo(
        accountId: Long, m: TdApi.Message, v: TdApi.Video, caption: TdApi.FormattedText?, kind: VideoKind, startTs: Int,
        spoiler: Boolean, prot: Boolean, alts: List<TdApi.AlternativeVideo>, boards: List<TdApi.VideoStoryboard>,
    ): ClassifiedMessage? {
        val key = v.video?.remote?.uniqueId.orEmpty()
        if (key.isEmpty()) return null
        val text = caption?.text.orEmpty()
        val name = v.fileName.orEmpty()
        val mime = v.mimeType.orEmpty()
        return ClassifiedMessage(
            base(accountId, m, key, v.video, kind, Confidence.HIGH, text, name, mime, extOf(name, mime), v.duration, v.width, v.height, v.supportsStreaming, v.thumbnail, v.minithumbnail, spoiler, prot, startTs, alts.isNotEmpty(), boards.isNotEmpty()),
            v.video, alts, boards,
        )
    }

    private fun fromDocument(accountId: Long, m: TdApi.Message, c: TdApi.MessageDocument, prot: Boolean): ClassifiedMessage? {
        val d = c.document ?: return null
        val key = d.document?.remote?.uniqueId.orEmpty()
        if (key.isEmpty()) return null
        val name = d.fileName.orEmpty()
        val mime = d.mimeType.orEmpty()
        val size = sizeOf(d.document)
        val confidence = MediaRules.classifyDocument(mime, name, size) ?: return null
        return ClassifiedMessage(
            base(accountId, m, key, d.document, VideoKind.DOCUMENT, confidence, c.caption?.text.orEmpty(), name, mime, extOf(name, mime), 0, 0, 0, false, d.thumbnail, d.minithumbnail, false, prot, 0, false, false),
            d.document,
        )
    }

    private fun fromAnimation(accountId: Long, m: TdApi.Message, c: TdApi.MessageAnimation, prot: Boolean): ClassifiedMessage? {
        val a = c.animation ?: return null
        val key = a.animation?.remote?.uniqueId.orEmpty()
        if (key.isEmpty()) return null
        val name = a.fileName.orEmpty()
        val mime = a.mimeType.orEmpty()
        return ClassifiedMessage(
            base(accountId, m, key, a.animation, VideoKind.NATIVE, Confidence.HIGH, c.caption?.text.orEmpty(), name, mime, extOf(name, mime), a.duration, a.width, a.height, true, a.thumbnail, a.minithumbnail, c.hasSpoiler, prot, 0, false, false),
            a.animation,
        )
    }

    private fun fromVideoNote(accountId: Long, m: TdApi.Message, c: TdApi.MessageVideoNote, prot: Boolean): ClassifiedMessage? {
        val n = c.videoNote ?: return null
        val key = n.video?.remote?.uniqueId.orEmpty()
        if (key.isEmpty()) return null
        return ClassifiedMessage(
            base(accountId, m, key, n.video, VideoKind.NATIVE, Confidence.HIGH, "", "", "video/mp4", "mp4", n.duration, n.length, n.length, true, n.thumbnail, n.minithumbnail, false, prot, 0, false, false),
            n.video,
        )
    }

    private fun base(
        accountId: Long, m: TdApi.Message, key: String, file: TdApi.File, kind: VideoKind, conf: Confidence, caption: String,
        fileName: String, mime: String, ext: String, durationSec: Int, width: Int, height: Int, streaming: Boolean,
        thumb: TdApi.Thumbnail?, mini: TdApi.Minithumbnail?, spoiler: Boolean, prot: Boolean, startTs: Int, hasAlts: Boolean, hasBoards: Boolean,
    ) = VideoItem(
        accountId = accountId,
        chatId = m.chatId,
        messageId = m.id,
        topicId = topicOf(m),
        mediaKey = key,
        fileIdCache = file.id,
        kind = kind,
        confidence = conf,
        title = MediaRules.buildTitle(caption, fileName, m.date.toLong()),
        caption = caption,
        fileName = fileName,
        mimeType = mime,
        ext = ext,
        sizeBytes = sizeOf(file),
        durationSec = durationSec.takeIf { it > 0 },
        width = width.takeIf { it > 0 },
        height = height.takeIf { it > 0 },
        supportsStreaming = streaming,
        date = m.date.toLong(),
        editDate = m.editDate.toLong(),
        albumId = m.mediaAlbumId,
        thumbUniqueId = thumb?.file?.remote?.uniqueId?.takeIf { it.isNotEmpty() },
        thumbFileIdCache = thumb?.file?.id ?: 0,
        minithumb = mini?.data?.let { if (it.size <= MINITHUMB_MAX) it else null },
        hasSpoiler = spoiler,
        isProtected = prot,
        startTimestamp = startTs,
        hasAlternatives = hasAlts,
        hasStoryboard = hasBoards,
    )
}
