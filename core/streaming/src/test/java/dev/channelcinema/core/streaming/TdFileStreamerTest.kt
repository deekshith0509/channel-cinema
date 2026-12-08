package dev.channelcinema.core.streaming

import dev.channelcinema.core.model.StreamErrorKind
import dev.channelcinema.core.model.StreamException
import dev.channelcinema.core.streaming.synthetic.SyntheticByteSource
import dev.channelcinema.testing.FakeUpstream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest
import kotlin.random.Random

class TdFileStreamerTest {
    private val mb = 1L shl 20
    private var upstream: FakeUpstream? = null
    private var streamer: TdFileStreamer? = null

    private fun setup(
        length: Long = 64 * mb,
        config: StreamingConfig = StreamingConfig(readAheadMin = 4 * mb, readAheadUnknown = 8 * mb, chunk = 2 * mb, urgentWindow = mb, probeWindow = mb, tickMs = 50),
        bandwidth: Long = 400_000_000,
        duration: Int? = null,
    ): ByteSource {
        val up = FakeUpstream(length, bytesPerSecond = bandwidth).also { upstream = it }
        val s = TdFileStreamer(up, length, "video/x-matroska", "t.mkv", config, duration).also { streamer = it }
        return s.newReader()
    }

    @After
    fun tearDown() {
        streamer?.stop()
        upstream?.shutdown()
    }

    private fun sha(start: Long, end: Long): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8192)
        var p = start
        while (p < end) {
            val n = minOf(buf.size.toLong(), end - p).toInt()
            SyntheticByteSource.fill(p, buf, 0, n)
            md.update(buf, 0, n)
            p += n
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun ByteSource.readFully(pos: Long, n: Int): ByteArray {
        val out = ByteArray(n)
        val got = read(pos, out, 0, n, ReadMode.FULL, Deadline.afterMillis(20_000))
        assertEquals(n, got)
        return out
    }

    @Test
    fun sequentialReadMatchesSource() {
        val r = setup(length = 8 * mb)
        val md = MessageDigest.getInstance("SHA-256")
        var pos = 0L
        val buf = ByteArray(256 * 1024)
        while (true) {
            val n = r.read(pos, buf, 0, buf.size, ReadMode.AT_LEAST_ONE, Deadline.afterMillis(20_000))
            if (n < 0) break
            md.update(buf, 0, n)
            pos += n
        }
        assertEquals(8 * mb, pos)
        assertEquals(sha(0, 8 * mb), md.digest().joinToString("") { "%02x".format(it) })
    }

    @Test
    fun hundredRandomSeeksReturnCorrectBytes() {
        val r = setup(length = 64 * mb)
        val rnd = Random(42)
        repeat(100) {
            val pos = rnd.nextLong(0, 64 * mb - 4096)
            val bytes = r.readFully(pos, 4096)
            val expected = ByteArray(4096).also { SyntheticByteSource.fill(pos, it, 0, 4096) }
            assertTrue("mismatch at $pos", bytes.contentEquals(expected))
        }
    }

    @Test
    fun readAtEofReturnsMinusOneAndClampsLength() {
        val r = setup(length = mb)
        assertEquals(-1, r.read(mb, ByteArray(10), 0, 10, ReadMode.AT_LEAST_ONE, Deadline.afterMillis(1000)))
        val out = ByteArray(100)
        val n = r.read(mb - 10, out, 0, 100, ReadMode.FULL, Deadline.afterMillis(10_000))
        assertEquals(10, n)
    }

    @Test
    fun tailProbeConcurrentWithHeadReader() {
        val r1 = setup(length = 128 * mb, bandwidth = 100_000_000)
        val r2 = streamer!!.newReader()
        r1.readFully(0, 65536)
        var tail: ByteArray? = null
        val t = Thread { tail = r2.readFully(128 * mb - 4096, 4096) }
        t.start()
        repeat(20) { r1.readFully(65536L * (it + 1), 65536) }
        t.join(20_000)
        val expected = ByteArray(4096).also { SyntheticByteSource.fill(128 * mb - 4096, it, 0, 4096) }
        assertTrue(tail!!.contentEquals(expected))
    }

    @Test
    fun readAheadPausesAtTargetAndCancels() {
        val r = setup(length = 256 * mb, bandwidth = 600_000_000)
        r.readFully(0, 4096)
        val deadline = System.currentTimeMillis() + 15_000
        while (upstream!!.cancelCalls.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue("download should be cancelled at read-ahead target", upstream!!.cancelCalls.get() > 0)
        assertTrue(upstream!!.downloadedBytes() < 64 * mb)
        assertFalse(upstream!!.isActive())
    }

    @Test
    fun hysteresisDoesNotReissueInsideActiveWindow() {
        val r = setup(length = 64 * mb, bandwidth = 50_000_000)
        r.readFully(0, 1024)
        r.readFully(1024, 1024)
        r.readFully(2048, 1024)
        val callsAtZero = upstream!!.downloadCalls.count { it.first == 0L }
        assertEquals(1, callsAtZero)
    }

    @Test
    fun seekReplacesWindow() {
        val r = setup(length = 128 * mb, bandwidth = 200_000_000)
        r.readFully(0, 4096)
        r.readFully(100 * mb, 4096)
        assertTrue(upstream!!.downloadCalls.any { it.first == 100 * mb })
    }

    @Test
    fun stallTimeoutThrowsStalled() {
        val cfg = StreamingConfig(stallTimeoutMs = 400, tickMs = 50)
        val up = FakeUpstream(8 * mb, bytesPerSecond = 1).also { upstream = it }
        val s = TdFileStreamer(up, 8 * mb, "video/mp4", "s.mp4", cfg).also { streamer = it }
        val r = s.newReader()
        try {
            r.read(4 * mb, ByteArray(4096), 0, 4096, ReadMode.FULL, Deadline.afterMillis(10_000))
            fail("expected STALLED")
        } catch (e: StreamException) {
            assertEquals(StreamErrorKind.STALLED, e.kind)
        }
    }

    @Test
    fun starvedReaderBailsWhileAnotherRegionDownloads() {
        // TDLib shape: a seek is "accepted" but a different region keeps downloading, so global
        // progress climbs forever while the reader's own region never fills. Pre-fix, the stall
        // timer keyed off global progress and the reader hung until its read deadline. Post-fix,
        // the per-reader timer bails on stallTimeoutMs.
        val cfg = StreamingConfig(stallTimeoutMs = 600, tickMs = 50)
        val up = FakeUpstream(64 * mb, bytesPerSecond = 200_000_000).also { it.pinToStart = true; upstream = it }
        val s = TdFileStreamer(up, 64 * mb, "video/mp4", "s.mp4", cfg).also { streamer = it }
        val r = s.newReader()
        val t0 = System.currentTimeMillis()
        try {
            r.read(60 * mb, ByteArray(4096), 0, 4096, ReadMode.FULL, Deadline.afterMillis(30_000))
            fail("expected STALLED; reader at 60MB never fills while region 0 downloads")
        } catch (e: StreamException) {
            assertEquals(StreamErrorKind.STALLED, e.kind)
        }
        val elapsed = System.currentTimeMillis() - t0
        assertTrue("took ${elapsed}ms; must bail on the per-reader stall timeout, not the 30s deadline", elapsed < 10_000)
    }

    @Test
    fun accessLostFailureWakesWaiters() {
        val up = FakeUpstream(8 * mb, bytesPerSecond = 1).also { upstream = it }
        val s = TdFileStreamer(up, 8 * mb, "video/mp4", "s.mp4", StreamingConfig(stallTimeoutMs = 60_000, tickMs = 50)).also { streamer = it }
        val r = s.newReader()
        Thread { Thread.sleep(300); up.failWith(StreamException(StreamErrorKind.ACCESS_LOST)) }.start()
        try {
            r.read(4 * mb, ByteArray(4096), 0, 4096, ReadMode.FULL, Deadline.afterMillis(30_000))
            fail("expected ACCESS_LOST")
        } catch (e: StreamException) {
            assertEquals(StreamErrorKind.ACCESS_LOST, e.kind)
        }
    }

    @Test
    fun closingReaderInterruptsWaitWithRevoked() {
        val up = FakeUpstream(8 * mb, bytesPerSecond = 1).also { upstream = it }
        val s = TdFileStreamer(up, 8 * mb, "video/mp4", "s.mp4", StreamingConfig(stallTimeoutMs = 60_000, tickMs = 50)).also { streamer = it }
        val r = s.newReader()
        Thread { Thread.sleep(300); r.close() }.start()
        try {
            r.read(4 * mb, ByteArray(4096), 0, 4096, ReadMode.FULL, Deadline.afterMillis(30_000))
            fail("expected REVOKED")
        } catch (e: StreamException) {
            assertEquals(StreamErrorKind.REVOKED, e.kind)
        }
    }

    @Test
    fun deleteFileResetsAvailableRanges() {
        val r = setup(length = 8 * mb)
        r.readFully(0, 4096)
        val before = upstream!!.updatesDelivered.get()
        upstream!!.deleteLocal()
        val observed = System.currentTimeMillis() + 15_000
        while (upstream!!.updatesDelivered.get() == before && System.currentTimeMillis() < observed) Thread.sleep(20)
        assertTrue("post-delete update was never delivered", upstream!!.updatesDelivered.get() > before)
        val again = r.readFully(0, 4096)
        val expected = ByteArray(4096).also { SyntheticByteSource.fill(0, it, 0, 4096) }
        val firstDiff = again.indices.firstOrNull { again[it] != expected[it] }
        assertTrue(
            "first mismatch at index $firstDiff; got=${again.take(8)} want=${expected.take(8)} calls=${upstream!!.downloadCalls} " +
                "prefixQueries=${upstream!!.prefixQueries.get()} snap=${streamer!!.snapshot()} state=${upstream!!.state()}",
            firstDiff == null,
        )
    }

    @Test
    fun appInitiatedDeleteResetsRangesImmediately() {
        val r = setup(length = 8 * mb)
        r.readFully(0, 4096)
        streamer!!.onFileDeleted()
        assertEquals(0L, streamer!!.snapshot().downloadedBytes)
        upstream!!.deleteLocal()
        val again = r.readFully(0, 4096)
        val expected = ByteArray(4096).also { SyntheticByteSource.fill(0, it, 0, 4096) }
        assertTrue(again.contentEquals(expected))
    }

    @Test
    fun downloadPauseCancelsAndStopsGrowth() {
        val r = setup(length = 256 * mb, bandwidth = 100_000_000)
        r.readFully(0, 4096)
        streamer!!.setDownloadPaused(true)
        Thread.sleep(300)
        val a = upstream!!.downloadedBytes()
        Thread.sleep(500)
        assertEquals(a, upstream!!.downloadedBytes())
    }

    @Test
    fun stopCancelsDownloadAndRejectsReads() {
        val r = setup(length = 64 * mb)
        r.readFully(0, 4096)
        streamer!!.stop()
        Thread.sleep(300)
        val a = upstream!!.downloadedBytes()
        Thread.sleep(400)
        assertEquals(a, upstream!!.downloadedBytes())
        try {
            r.read(0, ByteArray(10), 0, 10, ReadMode.FULL, Deadline.afterMillis(1000))
            fail("expected REVOKED")
        } catch (e: StreamException) {
            assertEquals(StreamErrorKind.REVOKED, e.kind)
        }
    }
}
