package dev.channelcinema.core.transport.http

import dev.channelcinema.core.model.StreamErrorKind
import dev.channelcinema.core.model.StreamException
import dev.channelcinema.core.streaming.ByteSource
import dev.channelcinema.core.streaming.Deadline
import dev.channelcinema.core.streaming.ReadMode
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PushbackInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Minimal HTTP/1.1 server bound to 127.0.0.1 with byte-range support (§7.2). */
class LoopbackServer(
    private val resolver: HttpStreamResolver,
    private val maxPerSession: Int = 6,
    private val maxTotal: Int = 24,
    private val headerTimeoutMs: Long = 10_000,
    private val keepAliveMs: Int = 15_000,
    val stats: ServerStats = ServerStats(),
) {
    private class Request(val method: String, val target: String, val version: String, val headers: Map<String, String>)

    private class BadRequest(val status: Int, val reason: String) : IOException(reason)

    private val perSession = ConcurrentHashMap<String, AtomicInteger>()
    private val activeSockets = ConcurrentHashMap<Socket, String>()
    private val total = AtomicInteger()

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    private var pool: ThreadPoolExecutor? = null

    val port: Int get() = server?.localPort ?: -1
    val isRunning: Boolean get() = server?.isClosed == false

    @Synchronized
    fun start(): Int {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val p = ThreadPoolExecutor(0, maxTotal + 2, 30, TimeUnit.SECONDS, SynchronousQueue()) { r ->
            Thread(r, "http-conn").apply { isDaemon = true }
        }
        server = ss
        pool = p
        Thread({ acceptLoop(ss, p) }, "http-accept").apply { isDaemon = true }.start()
        return ss.localPort
    }

    @Synchronized
    fun stop() {
        server?.let { runCatching { it.close() } }
        server = null
        activeSockets.keys.forEach { runCatching { it.close() } }
        pool?.shutdownNow()
        pool = null
    }

    fun closeSession(sessionId: String) {
        activeSockets.entries.filter { it.value == sessionId }.forEach { runCatching { it.key.close() } }
    }

    fun activeConnections(sessionId: String? = null): Int =
        if (sessionId == null) total.get() else perSession[sessionId]?.get() ?: 0

    fun urlFor(stream: HttpStream, token: String): String =
        "http://127.0.0.1:${start()}/v1/${stream.sessionId}/$token/${encodeSegment(stream.displayName)}"

    private fun acceptLoop(ss: ServerSocket, p: ThreadPoolExecutor) {
        while (!ss.isClosed) {
            val s = try {
                ss.accept()
            } catch (_: IOException) {
                return
            }
            if (total.incrementAndGet() > maxTotal) {
                total.decrementAndGet()
                stats.rejected503++
                runCatching {
                    s.soTimeout = 2000
                    writeHead(s.getOutputStream(), 503, "Service Unavailable", listOf("Retry-After" to "1", "Content-Length" to "0", "Connection" to "close"))
                    s.getOutputStream().flush()
                }
                runCatching { s.close() }
                continue
            }
            try {
                p.execute { handle(s) }
            } catch (_: Exception) {
                total.decrementAndGet()
                runCatching { s.close() }
            }
        }
    }

    private fun handle(socket: Socket) {
        var current: HttpStream? = null
        var reader: ByteSource? = null
        val copyBuf = ByteArray(256 * 1024)
        try {
            socket.tcpNoDelay = true
            val input = PushbackInputStream(BufferedInputStream(socket.getInputStream(), 8192), 1)
            val out = BufferedOutputStream(socket.getOutputStream(), 256 * 1024)
            while (!socket.isClosed) {
                val req = try {
                    readRequest(input, socket)
                } catch (e: BadRequest) {
                    writeHead(out, e.status, e.reason, listOf("Content-Length" to "0", "Connection" to "close"))
                    out.flush()
                    return
                } ?: return
                stats.requests++
                if (req.method != "GET" && req.method != "HEAD") {
                    writeHead(out, 405, "Method Not Allowed", listOf("Allow" to "GET, HEAD", "Content-Length" to "0", "Connection" to "close"))
                    out.flush()
                    return
                }
                val parts = parsePath(req.target)
                val stream = parts?.let { (id, token) -> resolver.find(id)?.takeIf { it.authorize(token) } }
                if (stream == null) {
                    stats.notFound++
                    writeHead(out, 404, "Not Found", listOf("Content-Length" to "0", "Connection" to "close"))
                    out.flush()
                    return
                }
                if (current?.sessionId != stream.sessionId) {
                    current?.let { release(it) }
                    reader?.close()
                    reader = null
                    current = null
                    if (!acquire(stream.sessionId)) {
                        stats.rejected503++
                        writeHead(out, 503, "Service Unavailable", listOf("Retry-After" to "1", "Content-Length" to "0", "Connection" to "close"))
                        out.flush()
                        return
                    }
                    activeSockets[socket] = stream.sessionId
                    current = stream
                    stream.onConnectionOpened()
                }
                stream.onRequest()
                if (reader == null) reader = stream.openReader()
                val keep = serve(req, stream, reader, input, out, socket, copyBuf)
                if (!keep) return
            }
        } catch (_: IOException) {
        } finally {
            reader?.let { runCatching { it.close() } }
            current?.let { release(it) }
            activeSockets.remove(socket)
            runCatching { socket.close() }
            total.decrementAndGet()
        }
    }

    private fun acquire(sessionId: String): Boolean {
        val c = perSession.computeIfAbsent(sessionId) { AtomicInteger() }
        while (true) {
            val v = c.get()
            if (v >= maxPerSession) return false
            if (c.compareAndSet(v, v + 1)) return true
        }
    }

    private fun release(stream: HttpStream) {
        perSession[stream.sessionId]?.let { c -> if (c.decrementAndGet() <= 0) perSession.remove(stream.sessionId, c) }
        stream.onConnectionClosed()
    }

    /** Returns true when the connection may be reused. */
    private fun serve(req: Request, stream: HttpStream, reader: ByteSource, input: PushbackInputStream, out: OutputStream, socket: Socket, copyBuf: ByteArray): Boolean {
        val length = stream.length
        val etag = "\"${stream.etag}\""
        val lastModified = httpDate(stream.lastModifiedMs)
        val closeAfter = req.headers["connection"]?.contains("close", ignoreCase = true) == true ||
            (req.version == "HTTP/1.0" && req.headers["connection"]?.contains("keep-alive", ignoreCase = true) != true)

        val range = RangeParser.parse(req.headers["range"], length, req.headers["if-range"], etag, lastModified)
        if (range is RangeResult.Full && range.multi) {
            stats.multiRangeRequests++
            stream.log("multi_range", "")
        }
        val common = listOf(
            "Accept-Ranges" to "bytes",
            "Content-Type" to stream.mimeType,
            "ETag" to etag,
            "Last-Modified" to lastModified,
            "Cache-Control" to "no-store",
            "Content-Disposition" to "inline; filename*=UTF-8''${rfc5987(stream.displayName)}",
            "Connection" to if (closeAfter) "close" else "keep-alive",
        )
        val start: Long
        val end: Long
        when (range) {
            is RangeResult.Unsatisfiable -> {
                writeHead(out, 416, "Range Not Satisfiable", common + listOf("Content-Range" to "bytes */$length", "Content-Length" to "0"))
                out.flush()
                return !closeAfter
            }
            is RangeResult.Partial -> {
                start = range.start
                end = range.end
                writeHead(out, 206, "Partial Content", common + listOf("Content-Range" to "bytes $start-$end/$length", "Content-Length" to (end - start + 1).toString()))
            }
            is RangeResult.Full -> {
                start = 0
                end = length - 1
                writeHead(out, 200, "OK", common + listOf("Content-Length" to length.toString()))
            }
        }
        if (req.method == "HEAD") {
            out.flush()
            return !closeAfter
        }
        return try {
            copyBody(reader, start, end + 1, input, out, socket, copyBuf)
            out.flush()
            !closeAfter
        } catch (_: IOException) {
            false
        }
    }

    private fun copyBody(reader: ByteSource, from: Long, endExclusive: Long, input: PushbackInputStream, out: OutputStream, socket: Socket, buf: ByteArray) {
        var pos = from
        while (pos < endExclusive) {
            val want = minOf(buf.size.toLong(), endExclusive - pos).toInt()
            val n = try {
                reader.read(pos, buf, 0, want, ReadMode.AT_LEAST_ONE, Deadline.afterMillis(1000))
            } catch (e: StreamException) {
                if (e.kind == StreamErrorKind.STALLED && e.message == "deadline") {
                    if (peerClosed(input, socket)) throw IOException("client disconnected")
                    continue
                }
                throw e
            }
            if (n < 0) throw IOException("unexpected EOF")
            out.write(buf, 0, n)
            pos += n
        }
    }

    /** Non-destructive check: a read returning -1 means the client closed its side. */
    private fun peerClosed(input: PushbackInputStream, socket: Socket): Boolean {
        val old = socket.soTimeout
        return try {
            socket.soTimeout = 1
            val b = input.read()
            if (b < 0) true else {
                input.unread(b)
                false
            }
        } catch (_: SocketTimeoutException) {
            false
        } catch (_: IOException) {
            true
        } finally {
            runCatching { socket.soTimeout = old }
        }
    }

    private fun readRequest(input: PushbackInputStream, socket: Socket): Request? {
        socket.soTimeout = keepAliveMs
        val first = try {
            input.read()
        } catch (_: SocketTimeoutException) {
            return null
        }
        if (first < 0) return null
        socket.soTimeout = headerTimeoutMs.toInt()
        val deadline = System.nanoTime() + headerTimeoutMs * 1_000_000L
        val sb = StringBuilder()
        sb.append(first.toChar())
        var lineLen = if (first == '\r'.code || first == '\n'.code) 0 else 1
        var firstLine = true
        var total = 1
        while (true) {
            if (System.nanoTime() > deadline) throw BadRequest(408, "Request Timeout")
            val b = try {
                input.read()
            } catch (_: SocketTimeoutException) {
                throw BadRequest(408, "Request Timeout")
            }
            if (b < 0) return null
            total++
            if (total > MAX_HEADERS) throw BadRequest(431, "Request Header Fields Too Large")
            sb.append(b.toChar())
            if (b == '\n'.code) {
                if (sb.endsWith("\r\n\r\n") || sb.endsWith("\n\n")) break
                firstLine = false
                lineLen = 0
            } else if (b != '\r'.code) {
                lineLen++
                if (firstLine && lineLen > MAX_REQUEST_LINE) throw BadRequest(414, "URI Too Long")
            }
        }
        val lines = sb.toString().split("\r\n", "\n").filter { it.isNotEmpty() }
        val rl = lines.firstOrNull()?.split(' ') ?: throw BadRequest(400, "Bad Request")
        if (rl.size != 3) throw BadRequest(400, "Bad Request")
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) {
            val i = l.indexOf(':')
            if (i <= 0) throw BadRequest(400, "Bad Request")
            headers[l.substring(0, i).trim().lowercase(Locale.ROOT)] = l.substring(i + 1).trim()
        }
        return Request(rl[0], rl[1], rl[2], headers)
    }

    private fun parsePath(target: String): Pair<String, String>? {
        val path = target.substringBefore('?')
        val seg = path.split('/')
        if (seg.size != 5 || seg[0] != "" || seg[1] != "v1" || seg[2].isEmpty() || seg[3].isEmpty() || seg[4].isEmpty()) return null
        return seg[2] to seg[3]
    }

    private fun writeHead(out: OutputStream, status: Int, reason: String, headers: List<Pair<String, String>>) {
        val sb = StringBuilder("HTTP/1.1 $status $reason\r\n")
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v.replace("\r", "").replace("\n", "")).append("\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    companion object {
        private const val MAX_REQUEST_LINE = 8 * 1024
        private const val MAX_HEADERS = 16 * 1024

        private val DATE_FORMAT = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC)

        fun httpDate(ms: Long): String = DATE_FORMAT.format(Instant.ofEpochMilli(ms))

        fun encodeSegment(name: String): String = URLEncoder.encode(name, "UTF-8").replace("+", "%20")

        fun rfc5987(name: String): String {
            val sb = StringBuilder()
            for (b in name.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xFF
                val ok = c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c.toChar() in "!#$&+-.^_`|~"
                if (ok) sb.append(c.toChar()) else sb.append('%').append("%02X".format(c))
            }
            return sb.toString()
        }
    }
}
