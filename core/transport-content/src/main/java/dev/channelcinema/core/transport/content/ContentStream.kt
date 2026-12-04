package dev.channelcinema.core.transport.content

import android.net.Uri
import dev.channelcinema.core.streaming.ByteSource

/** What the provider needs to know about one issued stream; implemented by the session layer. */
interface ContentStream {
    val sessionId: String
    val length: Long
    val mimeType: String
    val displayName: String

    /** Package allowed to open the URI (the chosen player), or null for app-internal use only. */
    val grantee: String?

    /** Constant-time token check plus a state check (only ISSUED/ACTIVE sessions pass). */
    fun authorize(token: String): Boolean

    fun openReader(): ByteSource
    fun onDescriptorOpened()
    fun onDescriptorReleased()
    fun log(event: String, detail: String)
}

fun interface ContentStreamResolver {
    fun find(sessionId: String): ContentStream?
}

/** Process-wide hook: a ContentProvider cannot take constructor injection, so the Application sets this. */
object StreamRegistryHolder {
    @Volatile
    var resolver: ContentStreamResolver? = null
}

object StreamUris {
    data class Parsed(val sessionId: String, val token: String, val name: String)

    fun build(authority: String, sessionId: String, token: String, displayName: String): Uri =
        Uri.Builder().scheme("content").authority(authority)
            .appendPath("v1").appendPath(sessionId).appendPath(token).appendPath(displayName).build()

    fun parse(uri: Uri): Parsed? = parseSegments(uri.pathSegments)

    fun parseSegments(seg: List<String>?): Parsed? {
        if (seg == null || seg.size != 4 || seg[0] != "v1" || seg[1].isEmpty() || seg[2].isEmpty() || seg[3].isEmpty()) return null
        return Parsed(seg[1], seg[2], seg[3])
    }
}
