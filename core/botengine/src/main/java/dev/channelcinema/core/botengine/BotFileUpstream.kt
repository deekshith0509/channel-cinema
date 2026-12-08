package dev.channelcinema.core.botengine

import dev.channelcinema.core.model.StreamErrorKind
import dev.channelcinema.core.model.StreamException
import dev.channelcinema.core.streaming.AvailableRanges
import dev.channelcinema.core.streaming.FileState
import dev.channelcinema.core.streaming.FileUpstream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import kotlin.coroutines.coroutineContext

/**
 * [FileUpstream] backed by the embedded bot engine.
 *
 * Fetches 4096-aligned blocks in parallel across the bot pool, writes them into a pre-sized
 * local cache file, and reports coverage through [FileState] so [TdFileStreamer] can read bytes
 * from that file via FileChannel — the existing streaming pipeline is reused unchanged.
 *
 * Block size adapts to the requested window size to reduce over-fetch on seeks, mirroring the
 * reference TG-FileStreamBot's `calculateBlockSize` function.
 *
 * [channelId] is the RAW MTProto channel id (see [toRawChannelId]).
 * [messageId] is the message in the cache channel all bots administer.
 */
class BotFileUpstream(
    private val engine: BotEngine,
    private val channelId: Long,
    private val messageId: Long,
    private val length: Long,
    private val cacheFile: File,
    private val scope: CoroutineScope,
    private val concurrency: Int = DEFAULT_CONCURRENCY,
) : FileUpstream {

    private val lock = Any()
    private val ranges = AvailableRanges()
    private val raf = RandomAccessFile(cacheFile, "rw").apply { setLength(length) }
    private val writeChannel: FileChannel =
        FileChannel.open(Paths.get(cacheFile.absolutePath), StandardOpenOption.WRITE)

    private var listener: FileUpstream.Listener? = null
    private var windowOffset = 0L
    private var job: Job? = null
    private var active = false
    private var closed = false

    override fun state(): FileState = synchronized(lock) {
        val covered = ranges.coveredEnd(windowOffset)
        FileState(
            localPath = cacheFile.absolutePath,
            downloadOffset = windowOffset,
            downloadedPrefixSize = maxOf(0L, covered - windowOffset),
            downloadedSize = ranges.totalBytes(),
            isActive = active,
            isCompleted = ranges.coveredEnd(0) >= length,
        )
    }

    override fun setListener(listener: FileUpstream.Listener?) {
        synchronized(lock) { this.listener = listener }
    }

    override fun download(offset: Long, limit: Long) {
        val end = minOf(length, offset + if (limit <= 0) length else limit)
        synchronized(lock) {
            if (closed) return
            job?.cancel()
            windowOffset = offset
            active = true
            job = scope.launch(Dispatchers.IO) { fetchWindow(offset, end) }
        }
    }

    override fun cancel() {
        synchronized(lock) {
            job?.cancel()
            job = null
            active = false
        }
    }

    override fun prefixSize(offset: Long): Long =
        synchronized(lock) { maxOf(0L, ranges.coveredEnd(offset) - offset) }

    /** Releases the cache file; call when the session is torn down. */
    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            job?.cancel()
            active = false
        }
        runCatching { writeChannel.close() }
        runCatching { raf.close() }
        runCatching { cacheFile.delete() }
    }

    private suspend fun fetchWindow(from: Long, to: Long) {
        val block = adaptiveBlockSize(to - from)
        var base = from - (from % block)
        try {
            while (base < to) {
                coroutineContext.ensureActive()
                val offsets = ArrayList<Long>(concurrency)
                var b = base
                while (b < to && offsets.size < concurrency) {
                    if (needsBlock(b, block)) offsets.add(b)
                    b += block
                }
                if (offsets.isNotEmpty()) {
                    coroutineScope {
                        offsets.map { off -> async(Dispatchers.IO) { fetchBlock(off, block) } }.awaitAll()
                    }
                    notifyState()
                }
                base = b
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: StreamException) {
            fail(e)
            return
        } catch (e: Exception) {
            fail(StreamException(classify(e), e.message, e))
            return
        }
        synchronized(lock) { active = false }
        notifyState()
    }

    private fun needsBlock(off: Long, block: Long): Boolean {
        val wantEnd = minOf(off + block, length)
        return synchronized(lock) { ranges.coveredEnd(off) < wantEnd }
    }

    private fun fetchBlock(off: Long, block: Long) {
        val limit = minOf(block, length - off).toInt()
        if (limit <= 0) return
        val data = engine.readChunk(channelId, messageId, off, limit)
        if (data.isEmpty()) return
        val write = minOf(data.size, limit)
        synchronized(lock) {
            writeChannel.write(ByteBuffer.wrap(data, 0, write), off)
            ranges.add(off, off + write)
        }
    }

    private fun notifyState() {
        synchronized(lock) { listener }?.onFileUpdate(state())
    }

    private fun fail(e: StreamException) {
        synchronized(lock) { active = false }
        synchronized(lock) { listener }?.onFailure(e)
    }

    private fun classify(e: Exception): StreamErrorKind {
        val m = e.message ?: return StreamErrorKind.IO
        return when {
            m.contains("CHANNEL_PRIVATE", true) || m.contains("CHAT_ADMIN", true) ||
                m.contains("forbidden", true) || m.contains("ACCESS_HASH_INVALID", true) -> StreamErrorKind.ACCESS_LOST
            else -> StreamErrorKind.IO
        }
    }

    companion object {
        const val BLOCK: Long = 1L shl 20          // 1 MiB default
        const val DEFAULT_CONCURRENCY = 6

        /**
         * Mirrors TG-FileStreamBot's calculateBlockSize: smaller windows use smaller blocks
         * to reduce over-fetch during seeks. All sizes are multiples of 4096 (Telegram alignment).
         */
        fun adaptiveBlockSize(windowBytes: Long): Long = when {
            windowBytes < 128 * 1024 -> 32 * 1024L
            windowBytes < 512 * 1024 -> 64 * 1024L
            windowBytes < 2 * 1024 * 1024 -> 128 * 1024L
            windowBytes < 10 * 1024 * 1024 -> 512 * 1024L
            else -> BLOCK
        }

        /**
         * Converts a TDLib supergroup/channel chat id (negative, e.g. -1001234567890)
         * to the raw MTProto channel id (positive, e.g. 1234567890) expected by the bot engine.
         */
        fun toRawChannelId(tdlibChatId: Long): Long {
            require(tdlibChatId < -1_000_000_000_000L) {
                "not a supergroup/channel id: $tdlibChatId (expected < -1_000_000_000_000)"
            }
            return -1_000_000_000_000L - tdlibChatId
        }
    }
}
