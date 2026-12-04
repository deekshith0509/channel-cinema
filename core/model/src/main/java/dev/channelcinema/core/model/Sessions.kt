package dev.channelcinema.core.model

enum class TransportKind { CONTENT, HTTP, BUILT_IN }

enum class SessionState { ISSUED, ACTIVE, IDLE, ENDING, ENDED }

enum class EndReason {
    USER_STOP, PLAYER_RESULT, FD_RELEASED, HTTP_IDLE, ISSUE_EXPIRED, SUPERSEDED,
    ACCESS_LOST, MEDIA_REPLACED, LOGGED_OUT, DISK_FULL, ERROR,
}

enum class PlayerId(val id: String, val packageName: String?, val label: String) {
    VLC("vlc", "org.videolan.vlc", "VLC"),
    MX_FREE("mx_free", "com.mxtech.videoplayer.ad", "MX Player"),
    MX_PRO("mx_pro", "com.mxtech.videoplayer.pro", "MX Player Pro"),
    MPV("mpv", "is.xyz.mpv", "mpv"),
    JUST("just", "com.brouken.player", "Just Player"),
    GENERIC("generic", null, "Other app"),
    BUILT_IN("built_in", null, "Built-in player");

    companion object {
        fun fromId(id: String?): PlayerId? = entries.firstOrNull { it.id == id }
    }
}

data class StreamSession(
    val id: String,
    val accountId: Long,
    val item: ItemKey,
    val fileId: Int,
    val transport: TransportKind,
    val grantee: String?,
    val createdAt: Long,
    val state: SessionState,
)

enum class BlockReason { DELETED, SECRET, PROTECTED, RESTRICTED, NOT_DOWNLOADABLE, UNKNOWN_SIZE, PROPERTIES_FAILED, ACCESS_LOST }

data class Eligibility(
    val externalAllowed: Boolean,
    val inAppAllowed: Boolean,
    val fileId: Int,
    val length: Long,
    val mediaKey: String,
    val mimeType: String,
    val displayName: String,
    val adsAvailable: Boolean,
    val isProtected: Boolean,
    val blockReason: BlockReason? = null,
    val restrictionText: String? = null,
)

enum class StreamErrorKind { STALLED, REVOKED, ACCESS_LOST, DISK_FULL, IO }

class StreamException(val kind: StreamErrorKind, message: String? = null, cause: Throwable? = null) :
    java.io.IOException(message ?: kind.name, cause)
