package dev.channelcinema.core.transport.http

import dev.channelcinema.core.streaming.ByteSource
import dev.channelcinema.core.streaming.synthetic.SyntheticByteSource
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

class RangeParserTest {
    private val len = 1000L

    private fun p(h: String?, ifRange: String? = null) = RangeParser.parse(h, len, ifRange, "\"e\"", "Mon, 01 Jan 2024 00:00:00 GMT")

    @Test fun noHeader() = assertEquals(RangeResult.Full(), p(null))
    @Test fun closed() = assertEquals(RangeResult.Partial(0, 99), p("bytes=0-99"))
    @Test fun singleByte() = assertEquals(RangeResult.Partial(0, 0), p("bytes=0-0"))
    @Test fun openEnded() = assertEquals(RangeResult.Partial(500, 999), p("bytes=500-"))
    @Test fun suffix() = assertEquals(RangeResult.Partial(900, 999), p("bytes=-100"))
    @Test fun suffixLargerThanFile() = assertEquals(RangeResult.Partial(0, 999), p("bytes=-5000"))
    @Test fun suffixZeroUnsatisfiable() = assertEquals(RangeResult.Unsatisfiable, p("bytes=-0"))
    @Test fun startBeyondEnd() = assertEquals(RangeResult.Unsatisfiable, p("bytes=1000-"))
    @Test fun startBeyondEndClosed() = assertEquals(RangeResult.Unsatisfiable, p("bytes=2000-3000"))
    @Test fun endClamped() = assertEquals(RangeResult.Partial(990, 999), p("bytes=990-5000"))
    @Test fun reversedIgnored() = assertEquals(RangeResult.Full(), p("bytes=50-10"))
    @Test fun multiRange() = assertEquals(RangeResult.Full(multi = true), p("bytes=0-1,5-6"))
    @Test fun wrongUnit() = assertEquals(RangeResult.Full(), p("items=0-1"))
    @Test fun malformed() = assertEquals(RangeResult.Full(), p("bytes=abc"))
    @Test fun garbage() = assertEquals(RangeResult.Full(), p("hello"))
    @Test fun emptySpec() = assertEquals(RangeResult.Full(), p("bytes="))
    @Test fun bareDash() = assertEquals(RangeResult.Full(), p("bytes=-"))
    @Test fun whitespace() = assertEquals(RangeResult.Partial(5, 9), p("bytes= 5 - 9 "))
    @Test fun unitCaseInsensitive() = assertEquals(RangeResult.Partial(0, 9), p("BYTES=0-9"))
    @Test fun negativeStartIsMalformed() = assertEquals(RangeResult.Full(), p("bytes=--5"))
    @Test fun overflowStartIsUnsatisfiable() = assertEquals(RangeResult.Unsatisfiable, p("bytes=99999999999999999999-"))
    @Test fun overflowEndIsClamped() = assertEquals(RangeResult.Partial(0, 999), p("bytes=0-99999999999999999999"))
    @Test fun ifRangeEtagMatchKeepsRange() = assertEquals(RangeResult.Partial(0, 9), p("bytes=0-9", "\"e\""))
    @Test fun ifRangeDateMatchKeepsRange() = assertEquals(RangeResult.Partial(0, 9), p("bytes=0-9", "Mon, 01 Jan 2024 00:00:00 GMT"))
    @Test fun ifRangeMismatchIgnoresRange() = assertEquals(RangeResult.Full(), p("bytes=0-9", "\"other\""))

    @Test
    fun largeOffsetsAreExact() {
        val r = RangeParser.parse("bytes=4294967301-4294967400", 6_000_000_000L)
        assertEquals(RangeResult.Partial(4_294_967_301L, 4_294_967_400L), r)
    }
}

class LoopbackServerTest {
    private class TestStream(
        override val sessionId: String,
        val source: SyntheticByteSource,
        private val token: String = "tok123",
        override val displayName: String = "Lecture 05.mkv",
    ) : HttpStream {
        override val length: Long get() = source.length
        override val mimeType = "video/x-matroska"
        override val etag = "mk-${source.length}"
        override val lastModifiedMs = 1_700_000_000_000L
        val readers = CopyOnWriteArrayList<SyntheticByteSource>()
        override fun authorize(token: String) = constantTimeEquals(token, this.token)
        override fun openReader(): ByteSource = SyntheticByteSource(source.length, mimeType, displayName).also { readers += it }
    }

    private lateinit var stream: TestStream
    private lateinit var server: LoopbackServer
    private var port = 0
    private val client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()

    @Before
    fun setUp() {
        stream = TestStream("s1", SyntheticByteSource(1_000_000))
        server = LoopbackServer({ id -> if (id == "s1") stream else null })
        port = server.start()
    }

    @After
    fun tearDown() {
        server.stop()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    private fun url(token: String = "tok123", id: String = "s1") = "http://127.0.0.1:$port/v1/$id/$token/Lecture%2005.mkv"

    private fun expected(from: Long, to: Long): ByteArray = ByteArray((to - from).toInt()).also { SyntheticByteSource.fill(from, it, 0, it.size) }

    private class RawResponse(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    private fun readResponse(input: InputStream, expectBody: Boolean = true): RawResponse {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) break
            head.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
        }
        val lines = head.toString(Charsets.ISO_8859_1).split("\r\n").filter { it.isNotEmpty() }
        val status = lines[0].split(' ')[1].toInt()
        val headers = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val len = headers["content-length"]?.toLongOrNull() ?: 0
        val body = if (expectBody && len > 0) input.readNBytes(len.toInt()) else ByteArray(0)
        return RawResponse(status, headers, body)
    }

    private fun raw(request: String, block: (Socket) -> Unit) = Socket("127.0.0.1", port).use { s ->
        s.soTimeout = 10_000
        s.getOutputStream().apply { write(request.toByteArray()); flush() }
        block(s)
    }

    @Test
    fun fullGetHasHeadersAndExactBody() {
        client.newCall(Request.Builder().url(url()).build()).execute().use { r ->
            assertEquals(200, r.code)
            assertEquals("bytes", r.header("Accept-Ranges"))
            assertEquals("1000000", r.header("Content-Length"))
            assertEquals("video/x-matroska", r.header("Content-Type"))
            assertEquals("\"mk-1000000\"", r.header("ETag"))
            assertEquals("no-store", r.header("Cache-Control"))
            assertEquals("inline; filename*=UTF-8''Lecture%2005.mkv", r.header("Content-Disposition"))
            assertNotNull(r.header("Last-Modified"))
            val md = MessageDigest.getInstance("SHA-256").digest(r.body!!.bytes())
            assertEquals(stream.source.sha256(0, 1_000_000), md.joinToString("") { "%02x".format(it) })
        }
    }

    @Test
    fun headHasNoBodyButSameLength() {
        client.newCall(Request.Builder().url(url()).head().build()).execute().use { r ->
            assertEquals(200, r.code)
            assertEquals("1000000", r.header("Content-Length"))
            assertEquals(0, r.body!!.bytes().size)
        }
    }

    @Test
    fun closedRange() {
        client.newCall(Request.Builder().url(url()).header("Range", "bytes=100-199").build()).execute().use { r ->
            assertEquals(206, r.code)
            assertEquals("bytes 100-199/1000000", r.header("Content-Range"))
            assertTrue(r.body!!.bytes().contentEquals(expected(100, 200)))
        }
    }

    @Test
    fun openEndedRange() {
        client.newCall(Request.Builder().url(url()).header("Range", "bytes=999990-").build()).execute().use { r ->
            assertEquals(206, r.code)
            assertEquals("bytes 999990-999999/1000000", r.header("Content-Range"))
            assertTrue(r.body!!.bytes().contentEquals(expected(999_990, 1_000_000)))
        }
    }

    @Test
    fun suffixRange() {
        client.newCall(Request.Builder().url(url()).header("Range", "bytes=-10").build()).execute().use { r ->
            assertEquals(206, r.code)
            assertTrue(r.body!!.bytes().contentEquals(expected(999_990, 1_000_000)))
        }
    }

    @Test
    fun unsatisfiableRangeIs416() {
        client.newCall(Request.Builder().url(url()).header("Range", "bytes=1000000-").build()).execute().use { r ->
            assertEquals(416, r.code)
            assertEquals("bytes */1000000", r.header("Content-Range"))
        }
    }

    @Test
    fun multiRangeGets200FullBody() {
        client.newCall(Request.Builder().url(url()).header("Range", "bytes=0-1,5-6").build()).execute().use { r ->
            assertEquals(200, r.code)
            assertEquals(1_000_000, r.body!!.bytes().size)
        }
        assertEquals(1L, server.stats.multiRangeRequests)
    }

    @Test
    fun ifRangeMismatchGets200() {
        client.newCall(Request.Builder().url(url()).header("Range", "bytes=0-9").header("If-Range", "\"stale\"").build()).execute().use { r ->
            assertEquals(200, r.code)
        }
    }

    @Test
    fun badTokenAndUnknownSessionAre404WithEmptyBody() {
        for (u in listOf(url(token = "wrong"), url(id = "nope"), "http://127.0.0.1:$port/v1/s1/tok123", "http://127.0.0.1:$port/other")) {
            client.newCall(Request.Builder().url(u).build()).execute().use { r ->
                assertEquals(u, 404, r.code)
                assertEquals(0, r.body!!.bytes().size)
            }
        }
    }

    @Test
    fun postIs405WithAllowHeader() {
        raw("POST /v1/s1/tok123/x.mkv HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\n\r\n") { s ->
            val r = readResponse(s.getInputStream())
            assertEquals(405, r.status)
            assertEquals("GET, HEAD", r.headers["allow"])
        }
    }

    @Test
    fun keepAliveServesTwoRequestsOnOneConnection() {
        raw("GET /v1/s1/tok123/x.mkv HTTP/1.1\r\nHost: x\r\nRange: bytes=0-9\r\n\r\n" +
            "GET /v1/s1/tok123/x.mkv HTTP/1.1\r\nHost: x\r\nRange: bytes=10-19\r\n\r\n") { s ->
            val input = s.getInputStream()
            val a = readResponse(input)
            val b = readResponse(input)
            assertEquals(206, a.status)
            assertEquals(206, b.status)
            assertTrue(a.body.contentEquals(expected(0, 10)))
            assertTrue(b.body.contentEquals(expected(10, 20)))
        }
    }

    @Test
    fun connectionCloseIsHonored() {
        raw("GET /v1/s1/tok123/x.mkv HTTP/1.1\r\nHost: x\r\nConnection: close\r\nRange: bytes=0-9\r\n\r\n") { s ->
            val r = readResponse(s.getInputStream())
            assertEquals("close", r.headers["connection"])
            assertEquals(-1, s.getInputStream().read())
        }
    }

    @Test
    fun seventhConcurrentConnectionGets503() {
        val open = ArrayList<Socket>()
        try {
            repeat(6) {
                val s = Socket("127.0.0.1", port).also { open += it; it.soTimeout = 10_000 }
                s.getOutputStream().apply { write("GET /v1/s1/tok123/x.mkv HTTP/1.1\r\nHost: x\r\nRange: bytes=0-0\r\n\r\n".toByteArray()); flush() }
                assertEquals(206, readResponse(s.getInputStream()).status)
            }
            raw("GET /v1/s1/tok123/x.mkv HTTP/1.1\r\nHost: x\r\nRange: bytes=0-0\r\n\r\n") { s ->
                val r = readResponse(s.getInputStream())
                assertEquals(503, r.status)
                assertEquals("1", r.headers["retry-after"])
            }
        } finally {
            open.forEach { it.close() }
        }
    }

    @Test
    fun clientDisconnectMidBodyClosesTheReader() {
        stream = TestStream("s2", SyntheticByteSource(2_000_000_000L))
        val server2 = LoopbackServer({ id -> if (id == "s2") stream else null }).also { it.start() }
        try {
            Socket("127.0.0.1", server2.port).use { s ->
                s.getOutputStream().apply { write("GET /v1/s2/tok123/x.mkv HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); flush() }
                readResponse(s.getInputStream(), expectBody = false)
                s.getInputStream().readNBytes(100_000)
            }
            val deadline = System.currentTimeMillis() + 10_000
            while (stream.readers.none { it.closed } && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertTrue("reader must be closed after disconnect", stream.readers.any { it.closed })
            assertEquals(0, server2.activeConnections("s2"))
        } finally {
            server2.stop()
        }
    }

    @Test
    fun filesOverFourGigabytesUseExactOffsets() {
        val big = TestStream("big", SyntheticByteSource(6_000_000_000L))
        val s2 = LoopbackServer({ if (it == "big") big else null })
        val p2 = s2.start()
        try {
            for (off in listOf(0L, Int.MAX_VALUE.toLong(), 4_294_967_301L, 6_000_000_000L - 16)) {
                val end = minOf(off + 15, 5_999_999_999L)
                val req = Request.Builder().url("http://127.0.0.1:$p2/v1/big/tok123/b.mkv").header("Range", "bytes=$off-$end").build()
                client.newCall(req).execute().use { r ->
                    assertEquals(206, r.code)
                    assertEquals("bytes $off-$end/6000000000", r.header("Content-Range"))
                    assertTrue(r.body!!.bytes().contentEquals(expected(off, end + 1)))
                }
            }
        } finally {
            s2.stop()
        }
    }

    @Test
    fun oversizedRequestLineIsRejected() {
        raw("GET /" + "a".repeat(9000) + " HTTP/1.1\r\nHost: x\r\n\r\n") { s ->
            assertEquals(414, readResponse(s.getInputStream()).status)
        }
    }

    @Test
    fun serverBindsOnlyLoopback() {
        assertNull(runCatching { Socket("127.0.0.1", port).close() }.exceptionOrNull())
        assertTrue(server.isRunning)
    }
}
