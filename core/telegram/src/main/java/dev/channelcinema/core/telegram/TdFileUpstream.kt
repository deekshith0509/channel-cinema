package dev.channelcinema.core.telegram

import dev.channelcinema.core.model.StreamErrorKind
import dev.channelcinema.core.model.StreamException
import dev.channelcinema.core.model.TdException
import dev.channelcinema.core.streaming.FileState
import dev.channelcinema.core.streaming.FileUpstream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi

fun TdApi.File.toState(): FileState = FileState(
    localPath = local.path?.takeIf { it.isNotEmpty() },
    downloadOffset = local.downloadOffset,
    downloadedPrefixSize = local.downloadedPrefixSize,
    downloadedSize = local.downloadedSize,
    isActive = local.isDownloadingActive,
    isCompleted = local.isDownloadingCompleted,
    canBeDownloaded = local.canBeDownloaded,
)

/** [FileUpstream] over TDLib. Download commands are serialized and coalesced so only the newest intent is sent. */
class TdFileUpstream(
    private val gateway: TdGateway,
    private val scope: CoroutineScope,
    initial: TdApi.File,
    private val refreshFileId: suspend () -> Int? = { null },
) : FileUpstream {
    private sealed interface Intent {
        data class Download(val offset: Long, val limit: Long) : Intent
        data object Cancel : Intent
    }

    @Volatile private var fileId = initial.id
    @Volatile private var cached = initial.toState()
    @Volatile private var listener: FileUpstream.Listener? = null
    @Volatile private var desired: Intent? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var updatesJob: Job? = null
    private var workerJob: Job? = null

    override fun state(): FileState = cached

    override fun setListener(listener: FileUpstream.Listener?) {
        this.listener = listener
        updatesJob?.cancel()
        workerJob?.cancel()
        if (listener == null) return
        updatesJob = scope.launch {
            gateway.updates.collect { u ->
                if (u is TdApi.UpdateFile && u.file.id == fileId) publish(u.file)
            }
        }
        workerJob = scope.launch { for (w in wake) execute(desired ?: continue) }
    }

    override fun download(offset: Long, limit: Long) {
        desired = Intent.Download(offset, limit)
        wake.trySend(Unit)
    }

    override fun cancel() {
        desired = Intent.Cancel
        wake.trySend(Unit)
    }

    override fun prefixSize(offset: Long): Long = runBlocking {
        runCatching { gateway.read(TdApi.GetFileDownloadedPrefixSize(fileId, offset)).size }.getOrDefault(0L)
    }

    override fun readPart(offset: Long, count: Int): ByteArray? = runBlocking {
        runCatching { gateway.read(TdApi.ReadFilePart(fileId, offset, count.toLong())).data }.getOrNull()
    }

    private fun publish(f: TdApi.File) {
        cached = f.toState()
        listener?.onFileUpdate(cached)
    }

    private suspend fun execute(intent: Intent) {
        when (intent) {
            is Intent.Cancel -> try {
                gateway.send(TdApi.CancelDownloadFile(fileId, false))
            } catch (_: TdException) {
            }
            is Intent.Download -> sendDownload(intent)
        }
    }

    private suspend fun sendDownload(d: Intent.Download) {
        var backoff = 1000L
        var refreshed = false
        for (attempt in 0..3) {
            if (desired !== d && desired != null) return
            try {
                publish(gateway.send(TdApi.DownloadFile(fileId, 16, d.offset, d.limit, false)))
                return
            } catch (e: TdException) {
                val wait = e.floodWaitSeconds
                android.util.Log.w("TgStall", "DownloadFile FAILED code=${e.code} msg=${e.message} flood=$wait attempt=$attempt")
                when {
                    isAccessError(e) -> return fail(StreamException(StreamErrorKind.ACCESS_LOST, e.message, e))
                    isFileReferenceError(e) && !refreshed -> {
                        refreshed = true
                        refreshFileId()?.let { fileId = it }
                    }
                    wait != null -> delay(wait * 1000L)
                    attempt < 3 -> {
                        delay(backoff)
                        backoff *= 2
                    }
                    else -> return fail(StreamException(StreamErrorKind.IO, e.message, e))
                }
            }
        }
    }

    private fun fail(e: StreamException) {
        listener?.onFailure(e)
    }

    private fun isAccessError(e: TdException) = e.code == 403 || e.message.contains("CHAT_ADMIN_REQUIRED") || e.message.contains("CHANNEL_PRIVATE") ||
        e.message.contains("Chat not found", true) || e.message.contains("CHAT_FORBIDDEN")

    private fun isFileReferenceError(e: TdException) = e.message.contains("FILE_REFERENCE", true) || e.message.contains("Wrong file identifier", true) ||
        e.message.contains("file reference", true) || e.code == 400
}
