package dev.channelcinema.core.streaming

import dev.channelcinema.core.model.StreamErrorKind
import dev.channelcinema.core.model.StreamException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.FileChannel
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class StreamerSnapshot(
    val windowOffset: Long,
    val windowLimit: Long,
    val generation: Long,
    val playhead: Long,
    val prefixAtPlayhead: Long,
    val bytesServed: Long,
    val waitingReaders: Int,
    val openReaders: Int,
    val downloadedBytes: Long,
    val downloading: Boolean,
)

/** One per TDLib file; shared by every reader of a session. */
class TdFileStreamer(
    private val upstream: FileUpstream,
    val length: Long,
    val mimeType: String,
    val displayName: String,
    private val config: StreamingConfig = StreamingConfig(),
    private val durationSec: Int? = null,
    private val isMetered: () -> Boolean = { false },
) {
    private class Demand(val readerId: Int, val position: Long, val t: Long)

    private class Stats {
        val samples = ArrayDeque<LongArray>()
        fun add(now: Long, bytes: Int) {
            samples.addLast(longArrayOf(now, bytes.toLong()))
            trim(now)
        }
        fun last5s(now: Long): Long {
            trim(now)
            return samples.sumOf { it[1] }
        }
        private fun trim(now: Long) {
            while (samples.isNotEmpty() && now - samples.first()[0] > PRIMARY_WINDOW_NANOS) samples.removeFirst()
        }
    }

    private val lock = ReentrantLock()
    private val cond = lock.newCondition()
    private val ranges = AvailableRanges()
    private val demands = HashMap<Int, Demand>()
    private val stats = HashMap<Int, Stats>()
    private val readerIds = AtomicInteger()
    private val served = AtomicLong()

    private var channel: FileChannel? = null
    private var channelPath: String? = null
    private var windowOffset = -1L
    private var windowLimit = 0L
    private var windowReaderId = -1
    private var windowAppliedAt = 0L
    private var windowProgressAt = 0L
    private var lastWindowCoveredEnd = 0L
    private var generation = 0L
    private var upstreamActive = false
    private var applyGraceUntil = 0L
    private var playhead = 0L
    private var lastDownloadedSize = 0L
    private var lastPrefix = 0L
    private var lastProgress = System.nanoTime()
    private var failure: StreamException? = null
    private var closed = false
    private var readAheadPaused = false
    private var downloadPaused = false
    private var waiting = 0
    private var downloadedSize = 0L
    private var pendingReset = false
    private var scheduler: ScheduledExecutorService? = null
    private val refs = AtomicInteger(0)

    /** Shared by several sessions of one file; the download stops when the last holder releases it. */
    fun retain(): TdFileStreamer {
        refs.incrementAndGet()
        return this
    }

    fun release() {
        if (refs.decrementAndGet() <= 0) stop()
    }

    private val listener = object : FileUpstream.Listener {
        override fun onFileUpdate(state: FileState) = lock.withLock {
            if (closed) return@withLock
            applyState(state)
            cond.signalAll()
            evaluate()
        }

        override fun onFailure(error: StreamException) = lock.withLock {
            failure = error
            cond.signalAll()
        }
    }

    fun start() = lock.withLock {
        if (scheduler != null || closed) return@withLock
        upstream.setListener(listener)
        applyState(upstream.state())
        scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "streamer-$displayName").apply { isDaemon = true } }
            .also { it.scheduleWithFixedDelay({ tick() }, config.tickMs, config.tickMs, TimeUnit.MILLISECONDS) }
    }

    fun newReader(): ByteSource {
        start()
        val id = readerIds.incrementAndGet()
        lock.withLock { stats[id] = Stats() }
        return Reader(id)
    }

    fun setReadAheadPaused(paused: Boolean) = lock.withLock {
        readAheadPaused = paused
        evaluate()
    }

    fun setDownloadPaused(paused: Boolean) = lock.withLock {
        downloadPaused = paused
        evaluate()
    }

    /** Call right before the app deletes the TDLib file; the reset update would arrive too late to rely on. */
    fun onFileDeleted() = lock.withLock {
        ranges.clear()
        lastDownloadedSize = 0
        lastPrefix = 0
        downloadedSize = 0
        upstreamActive = false
        windowOffset = -1
        windowLimit = 0
        applyGraceUntil = 0
        // Stop the in-flight download so it cannot keep filling ranges that point at a file the app
        // is about to delete, and ignore every upstream update until the next reader demand issues a
        // fresh download — any update arriving in that gap still describes the pre-delete file.
        pendingReset = true
        upstream.cancel()
        closeChannel()
        cond.signalAll()
    }

    fun snapshot(): StreamerSnapshot = lock.withLock {
        StreamerSnapshot(
            windowOffset, windowLimit, generation, playhead, ranges.coveredEnd(playhead) - playhead,
            served.get(), waiting, stats.size, downloadedSize, upstreamActive,
        )
    }

    fun stop() {
        var sched: ScheduledExecutorService? = null
        lock.withLock {
            if (closed) return
            closed = true
            sched = scheduler
            upstream.setListener(null)
            upstream.cancel()
            upstreamActive = false
            closeChannel()
            cond.signalAll()
        }
        sched?.shutdownNow()
    }

    private fun tick() {
        lock.withLock {
            if (closed) return
            val progressBefore = lastProgress
            applyState(upstream.state())
            if (lastProgress != progressBefore || waiting > 0) cond.signalAll()
            // Window-starvation watchdog: TDLib sometimes accepts a seeking DownloadFile but keeps
            // serving a different region (the pre-seek sequential download, an expired file
            // reference, a routing issue). The window we asked for then never fills while
            // downloadedSize climbs elsewhere, so global progress is not a liveness signal. If a
            // window has had a waiter but delivered no bytes of its own for WINDOW_STALL_NANOS,
            // cancel so the next evaluate() re-issues and forces TDLib to seek to our offset.
            if (upstreamActive && waiting > 0 && windowOffset >= 0 &&
                windowAppliedAt > 0L &&
                System.nanoTime() - maxOf(windowAppliedAt, windowProgressAt) > WINDOW_STALL_NANOS
            ) {
                cancelActive()
            }
            evaluate()
        }
    }

    // --- state tracking (lock held) ---

    private fun applyState(s: FileState) {
        if (s.localPath != channelPath) {
            closeChannel()
            channelPath = s.localPath
        }
        // After onFileDeleted() every pending/stale update still describes the pre-delete file; drop
        // them until the next fresh download (apply) lifts the gate.
        if (pendingReset) return
        if (s.downloadedSize < lastDownloadedSize || (s.downloadedSize == 0L && !s.isCompleted && ranges.totalBytes() > 0)) {
            ranges.clear()
            lastPrefix = 0
            upstreamActive = false
            windowOffset = -1
            windowLimit = 0
            applyGraceUntil = 0
        }
        if (s.isCompleted) {
            ranges.add(0, length)
        } else if (s.downloadedPrefixSize > 0) {
            ranges.add(s.downloadOffset, s.downloadOffset + s.downloadedPrefixSize)
        }
        if (s.downloadedSize > lastDownloadedSize || s.downloadedPrefixSize > lastPrefix || s.isCompleted) {
            lastProgress = System.nanoTime()
            // Extend the switch-grace only when the CURRENT window's own coverage strictly advances.
            // The old check merely asked whether the window had *any* coverage, so global
            // downloadedSize growth (TDLib filling a different reader's region) kept re-bumping this
            // and could starve a second reader after a seek — it could never win preemption.
            if (windowOffset >= 0) {
                val cov = ranges.coveredEnd(windowOffset)
                if (cov > lastWindowCoveredEnd) {
                    lastWindowCoveredEnd = cov
                    windowProgressAt = lastProgress
                }
            }
            if (s.isCompleted) windowProgressAt = lastProgress
        }
        lastDownloadedSize = s.downloadedSize
        downloadedSize = s.downloadedSize
        lastPrefix = s.downloadedPrefixSize
        if (s.isActive || s.isCompleted || System.nanoTime() > applyGraceUntil) upstreamActive = s.isActive && !s.isCompleted
    }

    private fun closeChannel() {
        try {
            channel?.close()
        } catch (_: IOException) {
        }
        channel = null
    }

    private fun readAheadTarget(): Long {
        val d = durationSec
        if (d == null || d <= 0) return config.readAheadUnknown
        val bitrate = length / d
        return (bitrate * config.readAheadSeconds(isMetered())).coerceIn(config.readAheadMin, config.readAheadMax)
    }

    private fun primaryReaderId(now: Long): Int? = stats.maxByOrNull { it.value.last5s(now) }?.takeIf { it.value.last5s(now) > 0 }?.key

    private fun otherReaderActive(exceptId: Int, now: Long): Boolean = stats.any { (id, st) -> id != exceptId && st.last5s(now) > 0 }

    private fun insideActiveWindow(p: Long): Boolean =
        upstreamActive && windowOffset >= 0 && p >= windowOffset && (windowLimit == 0L || p < windowOffset + windowLimit)

    /** Re-evaluates the download window; callers hold [lock]. */
    private fun evaluate() {
        if (closed) return
        if (downloadPaused) {
            cancelActive()
            return
        }
        // While a delete reset is pending, do not let read-ahead re-open a download into the file
        // being deleted; wait for a real reader demand to drive the first fresh download.
        if (pendingReset && demands.isEmpty()) return
        val now = System.nanoTime()
        val urgent = demands.values.maxByOrNull { it.t }
        if (urgent != null) {
            val p = urgent.position
            // Advance playhead immediately so read-ahead does not evaluate against the stale position
            // after this demand is served. Only skip this when another reader is actively tracking
            // ahead of the current playhead (e.g. dual-reader seek scrubbing).
            if (!otherReaderActive(urgent.readerId, now)) playhead = p
            if (insideActiveWindow(p)) return
            // Hysteresis: a download just issued for another reader keeps the single TDLib cursor for a
            // short grace. Without this, two readers in different regions (a container's header and its
            // trailing index) each preempt the other every cycle and neither region ever downloads.
            if (upstreamActive && windowReaderId >= 0 && windowReaderId != urgent.readerId &&
                now - maxOf(windowAppliedAt, windowProgressAt) < SWITCH_GRACE_NANOS
            ) {
                return
            }
            val far = Math.abs(p - playhead) > config.farProbeDistance && otherReaderActive(urgent.readerId, now)
            val limit = if (far) config.probeWindow else config.urgentWindow
            apply(p, minOf(limit, length - p), urgent.readerId)
            return
        }
        if (readAheadPaused) {
            cancelActive()
            return
        }
        val start = ranges.coveredEnd(playhead)
        val ahead = start - playhead
        if (ahead >= readAheadTarget() || start >= length) {
            cancelActive()
            return
        }
        if (insideActiveWindow(start)) return
        apply(start, minOf(config.chunk, length - start), readerId = -1)
    }

    private fun apply(offset: Long, limit: Long, readerId: Int) {
        if (limit <= 0) return
        // This fresh download defines new content; subsequent upstream updates are trustworthy again.
        pendingReset = false
        generation++
        windowOffset = offset
        windowLimit = limit
        windowReaderId = readerId
        windowAppliedAt = System.nanoTime()
        windowProgressAt = 0L
        lastWindowCoveredEnd = ranges.coveredEnd(offset)
        upstreamActive = true
        applyGraceUntil = System.nanoTime() + APPLY_GRACE_NANOS
        upstream.download(offset, limit)
    }

    private fun cancelActive() {
        if (upstreamActive) {
            upstreamActive = false
            windowOffset = -1
            windowLimit = 0
            windowReaderId = -1
            windowProgressAt = 0L
            upstream.cancel()
        }
    }

    // --- reading ---

    private inner class Reader(private val id: Int) : ByteSource {
        @Volatile
        private var closedFlag = false
        override val length: Long get() = this@TdFileStreamer.length
        override val mimeType: String get() = this@TdFileStreamer.mimeType
        override val displayName: String get() = this@TdFileStreamer.displayName

        override fun read(position: Long, dst: ByteArray, off: Int, size: Int, mode: ReadMode, deadline: Deadline): Int {
            if (closedFlag) throw StreamException(StreamErrorKind.REVOKED, "reader closed")
            if (position < 0) throw StreamException(StreamErrorKind.IO, "negative position")
            if (size == 0) return 0
            if (position >= length) return -1
            val want = minOf(size.toLong(), length - position).toInt()
            var total = 0
            while (total < want) {
                total += readSome(id, { closedFlag }, position + total, dst, off + total, want - total, deadline)
                if (mode == ReadMode.AT_LEAST_ONE) break
            }
            return total
        }

        override fun close() {
            closedFlag = true
            lock.withLock {
                demands.remove(id)
                stats.remove(id)
                cond.signalAll()
            }
        }
    }

    private fun readSome(id: Int, readerClosed: () -> Boolean, pos: Long, dst: ByteArray, off: Int, n: Int, deadline: Deadline): Int {
        val waitStart = System.nanoTime()
        var lastQuery = 0L
        var lastDiag = 0L
        var registered = false
        var lastLocalAdvance = waitStart
        var winTrackOffset = Long.MIN_VALUE
        var winTrackCov = 0L
        lock.lock()
        try {
            while (true) {
                if (closed || readerClosed()) throw StreamException(StreamErrorKind.REVOKED, "closed")
                failure?.let { throw it }
                if (Thread.interrupted()) throw StreamException(StreamErrorKind.REVOKED, "interrupted")
                val end = ranges.coveredEnd(pos)
                if (end > pos) {
                    val take = minOf(n.toLong(), end - pos).toInt()
                    val ch = ensureChannel()
                    lock.unlock()
                    val got = try {
                        readFile(ch, pos, dst, off, take)
                    } catch (_: ClosedChannelException) {
                        -2
                    } finally {
                        lock.lock()
                    }
                    if (got == -2) {
                        channel = null
                        continue
                    }
                    if (got <= 0) throw StreamException(StreamErrorKind.IO, "short read at $pos")
                    onServed(id, pos, got)
                    demands.remove(id)
                    return got
                }
                val now = System.nanoTime()
                // Per-reader liveness: reset the stall clock only when the download window that
                // targets THIS reader's position advances its own coverage. Global progress (TDLib
                // filling another reader's region) must not keep a starved reader alive — that was
                // the root cause of the indefinite "buffering forever" hang.
                if (insideActiveWindow(pos)) {
                    val cov = ranges.coveredEnd(windowOffset)
                    if (windowOffset != winTrackOffset) {
                        winTrackOffset = windowOffset
                        winTrackCov = cov
                    } else if (cov > winTrackCov) {
                        winTrackCov = cov
                        lastLocalAdvance = now
                    }
                }
                if (!registered) {
                    demands[id] = Demand(id, pos, now)
                    registered = true
                    waiting++
                    evaluate()
                }
                if (now - lastDiag > 1_000_000_000L) {
                    lastDiag = now
                    android.util.Log.w(
                        "TgStall",
                        "r$id pos=$pos covEnd=${ranges.coveredEnd(pos)} playhead=$playhead win=[$windowOffset,+$windowLimit] active=$upstreamActive dled=$downloadedSize prefix=$lastPrefix len=$length path=${channelPath != null} waiters=$waiting",
                    )
                }
                if (now - lastQuery >= config.prefixRequeryMs * 1_000_000L) {
                    lastQuery = now
                    lock.unlock()
                    val prefix = try {
                        upstream.prefixSize(pos)
                    } catch (_: Exception) {
                        0L
                    } finally {
                        lock.lock()
                    }
                    if (prefix > 0) {
                        ranges.add(pos, pos + prefix)
                        continue
                    }
                }
                if (deadline.expired()) throw StreamException(StreamErrorKind.STALLED, "deadline")
                val timeoutMs = if (downloadedSize == 0L && lastPrefix == 0L) config.coldStartTimeoutMs else config.stallTimeoutMs
                if (now - lastLocalAdvance > timeoutMs * 1_000_000L) throw StreamException(StreamErrorKind.STALLED, "no progress")
                val remaining = minOf(deadline.remainingNanos(), POLL_NANOS)
                try {
                    cond.awaitNanos(maxOf(remaining, 1L))
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw StreamException(StreamErrorKind.REVOKED, "interrupted", e)
                }
            }
        } finally {
            if (registered) {
                waiting--
                demands.remove(id)
            }
            lock.unlock()
        }
    }

    private fun onServed(id: Int, pos: Long, n: Int) {
        val now = System.nanoTime()
        stats[id]?.add(now, n)
        served.addAndGet(n.toLong())
        if (primaryReaderId(now) == id) playhead = pos + n
    }

    private fun ensureChannel(): FileChannel? {
        channel?.takeIf { it.isOpen }?.let { return it }
        val path = channelPath ?: return null
        return try {
            FileChannel.open(Paths.get(path), StandardOpenOption.READ).also { channel = it }
        } catch (_: IOException) {
            null
        }
    }

    private fun readFile(ch: FileChannel?, pos: Long, dst: ByteArray, off: Int, n: Int): Int {
        check(pos + n <= length) { "read beyond length" }
        if (ch == null) {
            val part = upstream.readPart(pos, n) ?: return -1
            System.arraycopy(part, 0, dst, off, part.size)
            return part.size
        }
        val buf = ByteBuffer.wrap(dst, off, n)
        var read = 0
        while (read < n) {
            val r = ch.read(buf, pos + read)
            if (r <= 0) break
            read += r
        }
        return read
    }

    private companion object {
        const val PRIMARY_WINDOW_NANOS = 5_000_000_000L
        const val APPLY_GRACE_NANOS = 300_000_000L
        const val POLL_NANOS = 100_000_000L
        const val SWITCH_GRACE_NANOS = 8_000_000_000L
        const val WINDOW_STALL_NANOS = 8_000_000_000L
    }
}
