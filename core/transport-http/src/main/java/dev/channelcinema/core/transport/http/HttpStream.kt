package dev.channelcinema.core.transport.http

import dev.channelcinema.core.streaming.ByteSource
import java.security.MessageDigest

/** What the HTTP server needs to know about one issued stream; implemented by the session layer. */
interface HttpStream {
    val sessionId: String
    val length: Long
    val mimeType: String
    val displayName: String
    val etag: String
    val lastModifiedMs: Long

    /** Constant-time token check plus a state check (only ISSUED/ACTIVE sessions pass). */
    fun authorize(token: String): Boolean

    /** Creates a reader for one connection; the server closes it when the connection ends. */
    fun openReader(): ByteSource

    fun onRequest() {}
    fun onConnectionOpened() {}
    fun onConnectionClosed() {}
    fun log(event: String, detail: String) {}
}

fun interface HttpStreamResolver {
    fun find(sessionId: String): HttpStream?
}

fun constantTimeEquals(a: String, b: String): Boolean =
    MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

class ServerStats {
    @Volatile var requests = 0L
    @Volatile var multiRangeRequests = 0L
    @Volatile var rejected503 = 0L
    @Volatile var notFound = 0L
}
