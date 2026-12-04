package dev.channelcinema.core.streaming.synthetic

import dev.channelcinema.core.model.StreamErrorKind
import dev.channelcinema.core.model.StreamException
import dev.channelcinema.core.streaming.ByteSource
import dev.channelcinema.core.streaming.Deadline
import dev.channelcinema.core.streaming.ReadMode

/** An in-memory asset served with simulated bandwidth and first-byte latency. */
class ThrottledAssetSource(
    private val data: ByteArray,
    override val mimeType: String,
    override val displayName: String,
    private val bytesPerSecond: Long = 2_000_000,
    private val latencyMs: Long = 0,
) : ByteSource {
    override val length: Long get() = data.size.toLong()

    @Volatile
    private var closed = false

    @Volatile
    var bytesServed = 0L
        private set

    @Volatile
    var maxOffsetRead = 0L
        private set

    @Volatile
    var firstReadAtMs = 0L
        private set

    private val readLog = java.util.concurrent.CopyOnWriteArrayList<Long>()
    val readOffsets: List<Long> get() = readLog.toList()

    override fun read(position: Long, dst: ByteArray, off: Int, size: Int, mode: ReadMode, deadline: Deadline): Int {
        if (closed) throw StreamException(StreamErrorKind.REVOKED, "closed")
        if (position >= length) return -1
        val n = minOf(size.toLong(), length - position).toInt()
        if (firstReadAtMs == 0L) firstReadAtMs = System.currentTimeMillis()
        if (latencyMs > 0) sleep(latencyMs)
        if (bytesPerSecond > 0) sleep(n * 1000L / bytesPerSecond)
        System.arraycopy(data, position.toInt(), dst, off, n)
        bytesServed += n
        readLog += position
        if (position + n > maxOffsetRead) maxOffsetRead = position + n
        return n
    }

    private fun sleep(ms: Long) {
        if (ms <= 0) return
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            throw StreamException(StreamErrorKind.REVOKED, "interrupted", e)
        }
    }

    override fun close() {
        closed = true
    }
}
