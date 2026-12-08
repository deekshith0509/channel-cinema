package dev.channelcinema.testing

import dev.channelcinema.core.model.StreamException
import dev.channelcinema.core.streaming.AvailableRanges
import dev.channelcinema.core.streaming.FileState
import dev.channelcinema.core.streaming.FileUpstream
import dev.channelcinema.core.streaming.synthetic.SyntheticByteSource
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * TDLib-like upstream: one active range per file, a new [download] replaces it,
 * data is written to a real sparse file and progress is reported asynchronously.
 */
class FakeUpstream(
    val length: Long,
    private val bytesPerSecond: Long = 200_000_000,
    private val latencyMs: Long = 0,
    private val chunkBytes: Int = 64 * 1024,
) : FileUpstream {
    val file: File = File.createTempFile("fake-upstream-", ".bin").also { it.deleteOnExit() }
    private val raf = RandomAccessFile(file, "rw").also { it.setLength(length) }
    private val lock = Object()
    private val downloaded = AvailableRanges()

    private var winOffset = 0L
    private var winEnd = 0L
    private var pos = 0L
    private var active = false
    private var gen = 0L
    private var dirty = false
    private var stopped = false
    private var listener: FileUpstream.Listener? = null

    val downloadCalls = CopyOnWriteArrayList<Pair<Long, Long>>()
    val cancelCalls = AtomicInteger()
    val prefixQueries = AtomicInteger()
    val updatesDelivered = AtomicInteger()

    /**
     * When true, every [download] is redirected to serve from the file start regardless of the
     * requested offset — simulating TDLib accepting a seeking DownloadFile but continuing to serve
     * a different region. This is the shape that used to hang a reader waiting on the requested
     * region while global progress kept climbing elsewhere.
     */
    @Volatile
    var pinToStart = false

    private val worker = Thread({ run() }, "fake-upstream").apply { isDaemon = true; start() }

    private fun run() {
        while (true) {
            var writeStart = -1L
            var writeLen = 0
            var myGen = 0L
            var fire: Boolean
            synchronized(lock) {
                while (!stopped && !dirty && !(active && pos < winEnd)) lock.wait()
                if (stopped) return
                if (active && pos < winEnd) {
                    writeStart = pos
                    writeLen = minOf(chunkBytes.toLong(), winEnd - pos).toInt()
                    myGen = gen
                }
                fire = dirty
                dirty = false
            }
            if (writeStart >= 0) {
                if (latencyMs > 0 && writeStart == winOffset) Thread.sleep(latencyMs)
                if (bytesPerSecond > 0) Thread.sleep(maxOf(1L, writeLen * 1000L / bytesPerSecond))
                val buf = ByteArray(writeLen)
                SyntheticByteSource.fill(writeStart, buf, 0, writeLen)
                synchronized(lock) {
                    if (gen == myGen) {
                        raf.seek(writeStart)
                        raf.write(buf)
                        downloaded.add(writeStart, writeStart + writeLen)
                        pos = writeStart + writeLen
                        if (pos >= winEnd) active = false
                    }
                }
                fire = true
            }
            if (fire) {
                val snapshot = synchronized(lock) { compute().also { delivered = it } }
                listener?.onFileUpdate(snapshot)
                updatesDelivered.incrementAndGet()
            }
        }
    }

    /** Last snapshot handed to the listener, like TDLib's cached File: never newer than delivered updates. */
    private var delivered: FileState? = null

    override fun state(): FileState = synchronized(lock) { delivered ?: compute() }

    private fun compute(): FileState {
        val total = downloaded.totalBytes()
        return FileState(
            localPath = file.absolutePath,
            downloadOffset = winOffset,
            downloadedPrefixSize = downloaded.coveredEnd(winOffset) - winOffset,
            downloadedSize = total,
            isActive = active,
            isCompleted = total >= length,
        )
    }

    override fun download(offset: Long, limit: Long) {
        synchronized(lock) {
            val servedOffset = if (pinToStart) 0L else offset
            val servedLimit = if (pinToStart) length else limit
            winOffset = servedOffset
            winEnd = if (servedLimit == 0L) length else minOf(length, servedOffset + servedLimit)
            pos = servedOffset
            active = true
            gen++
            dirty = true
            downloadCalls += offset to limit
            lock.notifyAll()
        }
    }

    override fun cancel() {
        cancelCalls.incrementAndGet()
        synchronized(lock) {
            active = false
            gen++   // discard any chunk already captured before this cancel
            dirty = true
            lock.notifyAll()
        }
    }

    override fun prefixSize(offset: Long): Long {
        prefixQueries.incrementAndGet()
        return synchronized(lock) { downloaded.coveredEnd(offset) - offset }
    }

    override fun setListener(listener: FileUpstream.Listener?) {
        this.listener = listener
    }

    fun downloadedBytes(): Long = synchronized(lock) { downloaded.totalBytes() }

    fun isActive(): Boolean = synchronized(lock) { active }

    /** Simulates `deleteFile`. */
    fun deleteLocal() {
        synchronized(lock) {
            downloaded.clear()
            raf.setLength(0)
            raf.setLength(length)
            active = false
            gen++
            dirty = true
            lock.notifyAll()
        }
    }

    fun failWith(error: StreamException) {
        listener?.onFailure(error)
    }

    fun shutdown() {
        synchronized(lock) {
            stopped = true
            lock.notifyAll()
        }
        worker.join(1000)
        raf.close()
        file.delete()
    }
}
