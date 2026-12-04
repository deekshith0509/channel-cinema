package dev.channelcinema.core.playback

import dev.channelcinema.core.model.EndReason
import dev.channelcinema.core.model.ItemKey
import dev.channelcinema.core.model.SessionState
import dev.channelcinema.core.model.TransportKind
import dev.channelcinema.core.streaming.ByteSource
import dev.channelcinema.core.streaming.StreamerSnapshot
import dev.channelcinema.core.streaming.StreamingConfig
import dev.channelcinema.core.streaming.TdFileStreamer
import dev.channelcinema.core.transport.content.ContentStream
import dev.channelcinema.core.transport.content.ContentStreamResolver
import dev.channelcinema.core.transport.http.HttpStream
import dev.channelcinema.core.transport.http.HttpStreamResolver
import dev.channelcinema.core.transport.http.constantTimeEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

interface GrantController {
    fun grant(packageName: String, uriString: String)
    fun revoke(packageName: String, uriString: String)
}

fun interface SessionLogger {
    fun log(sessionId: String, event: String, detail: String)
}

interface HttpControl {
    fun closeSession(sessionId: String)
}

data class SessionInfo(
    val id: String,
    val groupId: String,
    val item: ItemKey,
    val title: String,
    val playerLabel: String,
    val transport: TransportKind,
    val state: SessionState,
    val primary: Boolean,
)

data class SessionSpec(
    val accountId: Long,
    val item: ItemKey,
    val fileId: Int,
    val mediaKey: String,
    val length: Long,
    val mimeType: String,
    val displayName: String,
    val title: String,
    val lastModifiedMs: Long,
    val transport: TransportKind,
    val grantee: String?,
    val playerLabel: String,
    val groupId: String,
    val primary: Boolean = true,
)

/** Called once when a session ends, so the caller can apply the cache policy to its file. */
fun interface SessionEndListener {
    fun onEnded(session: ManagedSession, reason: EndReason)
}

/** One issued stream. Implements both transport-facing views of a session. */
class ManagedSession internal constructor(
    val spec: SessionSpec,
    val id: String,
    internal val token: String,
    val createdAt: Long,
    private val manager: SessionManager,
    private val streamerProvider: (ManagedSession) -> TdFileStreamer,
) : ContentStream, HttpStream {
    @Volatile var state: SessionState = SessionState.ISSUED
        internal set

    @Volatile var endReason: EndReason? = null
        internal set

    /** URIs handed to the player for this session; revoked when it ends. */
    @Volatile var uris: List<String> = emptyList()
        internal set

    @Volatile private var streamer: TdFileStreamer? = null
    private val streamerLock = Any()
    internal val openDescriptors = AtomicInteger()
    internal val openConnections = AtomicInteger()

    @Volatile internal var lastActivityAt = createdAt
    internal var fdGraceJob: Job? = null
    internal var idleJob: Job? = null
    internal var expiryJob: Job? = null

    override val sessionId: String get() = id
    override val length: Long get() = spec.length
    override val mimeType: String get() = spec.mimeType
    override val displayName: String get() = spec.displayName
    override val grantee: String? get() = spec.grantee
    override val etag: String get() = "${spec.mediaKey}-${spec.length}"
    override val lastModifiedMs: Long get() = spec.lastModifiedMs

    val currentStreamer: TdFileStreamer? get() = streamer

    fun snapshot(): StreamerSnapshot? = streamer?.snapshot()

    override fun authorize(token: String): Boolean =
        (state == SessionState.ISSUED || state == SessionState.ACTIVE || state == SessionState.IDLE) && constantTimeEquals(token, this.token)

    override fun openReader(): ByteSource {
        if (state == SessionState.ENDING || state == SessionState.ENDED) throw dev.channelcinema.core.model.StreamException(dev.channelcinema.core.model.StreamErrorKind.REVOKED, "session ended")
        val s = synchronized(streamerLock) { streamer ?: streamerProvider(this).also { streamer = it } }
        manager.markActive(this)
        return s.newReader()
    }

    override fun onDescriptorOpened() = manager.descriptorOpened(this)
    override fun onDescriptorReleased() = manager.descriptorReleased(this)
    override fun onRequest() = manager.touch(this)
    override fun onConnectionOpened() = manager.connectionOpened(this)
    override fun onConnectionClosed() = manager.connectionClosed(this)
    override fun log(event: String, detail: String) = manager.logEvent(this, event, detail)

    internal fun stopStreamer() {
        val s = synchronized(streamerLock) { streamer.also { streamer = null } }
        s?.release()
    }
}

/** Owns every issued session: one external group at a time, supersession, grace timers and the stop sequence (§9). */
class SessionManager(
    private val scope: CoroutineScope,
    private val config: StreamingConfig,
    private val grants: GrantController,
    private val logger: SessionLogger,
    private val clock: () -> Long = System::currentTimeMillis,
    private val http: HttpControl? = null,
    private val streamerProvider: (ManagedSession) -> TdFileStreamer,
) : ContentStreamResolver, HttpStreamResolver {
    private val sessions = ConcurrentHashMap<String, ManagedSession>()
    private val random = SecureRandom()
    var endListener: SessionEndListener? = null

    private val _active = MutableStateFlow<List<SessionInfo>>(emptyList())
    val active: StateFlow<List<SessionInfo>> = _active

    override fun find(sessionId: String): ManagedSession? = sessions[sessionId]?.takeIf { it.state != SessionState.ENDED }

    private fun newToken(): String {
        val b = ByteArray(16)
        random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    /** Issues a stream. [uriFactory] builds the URIs from the new id and token; each is granted to the grantee. */
    fun issue(spec: SessionSpec, uriFactory: (id: String, token: String) -> List<String> = { _, _ -> emptyList() }): ManagedSession {
        if (spec.primary) {
            sessions.values.filter { it.spec.groupId != spec.groupId && it.state != SessionState.ENDING && it.state != SessionState.ENDED }
                .forEach { end(it, EndReason.SUPERSEDED) }
        }
        val id = newToken().take(11)
        val s = ManagedSession(spec, id, newToken(), clock(), this, streamerProvider)
        sessions[id] = s
        s.uris = uriFactory(id, s.token)
        spec.grantee?.let { pkg -> s.uris.forEach { grants.grant(pkg, it) } }
        if (spec.primary) {
            s.expiryJob = scope.launch {
                delay(config.issueExpiryMs)
                if (s.state == SessionState.ISSUED) end(s, EndReason.ISSUE_EXPIRED)
            }
        }
        logger.log(id, "issued", "transport=${spec.transport} primary=${spec.primary}")
        publish()
        return s
    }

    internal fun markActive(s: ManagedSession) {
        if (s.state == SessionState.ISSUED || s.state == SessionState.IDLE) {
            s.state = SessionState.ACTIVE
            s.expiryJob?.cancel()
            logger.log(s.id, "opened", "")
            publish()
        }
        touch(s)
    }

    internal fun touch(s: ManagedSession) {
        s.lastActivityAt = clock()
    }

    internal fun descriptorOpened(s: ManagedSession) {
        s.openDescriptors.incrementAndGet()
        s.fdGraceJob?.cancel()
        markActive(s)
    }

    internal fun descriptorReleased(s: ManagedSession) {
        if (s.openDescriptors.decrementAndGet() > 0) return
        if (s.state == SessionState.ENDING || s.state == SessionState.ENDED) return
        s.state = SessionState.IDLE
        publish()
        s.fdGraceJob?.cancel()
        s.fdGraceJob = scope.launch {
            delay(config.fdReleaseGraceMs)
            if (s.openDescriptors.get() == 0) end(s, EndReason.FD_RELEASED)
        }
    }

    internal fun connectionOpened(s: ManagedSession) {
        s.openConnections.incrementAndGet()
        s.idleJob?.cancel()
        markActive(s)
    }

    internal fun connectionClosed(s: ManagedSession) {
        if (s.openConnections.decrementAndGet() > 0) return
        if (s.state == SessionState.ENDING || s.state == SessionState.ENDED) return
        touch(s)
        s.idleJob?.cancel()
        s.idleJob = scope.launch {
            // HTTP has no close signal, so a session with no open connection and no request expires.
            while (true) {
                val remaining = s.lastActivityAt + config.httpIdleExpiryMs - clock()
                if (remaining <= 0) break
                delay(remaining)
            }
            if (s.openConnections.get() == 0) end(s, EndReason.HTTP_IDLE)
        }
    }

    internal fun logEvent(s: ManagedSession, event: String, detail: String) = logger.log(s.id, event, detail)

    /** The player returned a result; the session stays up briefly because players can hold descriptors a moment longer. */
    fun onPlayerResult(sessionId: String) {
        val s = sessions[sessionId] ?: return
        scope.launch {
            delay(config.resultEndGraceMs)
            end(s, EndReason.PLAYER_RESULT)
        }
    }

    fun endGroup(groupId: String, reason: EndReason) {
        sessions.values.filter { it.spec.groupId == groupId }.forEach { end(it, reason) }
    }

    fun endAll(reason: EndReason) {
        sessions.values.toList().forEach { end(it, reason) }
    }

    fun endSession(sessionId: String, reason: EndReason) {
        sessions[sessionId]?.let { end(it, reason) }
    }

    /** Stop sequence (§9.3): reject new opens, revoke grants, close sockets, cancel waits and downloads, then log. */
    fun end(s: ManagedSession, reason: EndReason) {
        synchronized(s) {
            if (s.state == SessionState.ENDING || s.state == SessionState.ENDED) return
            s.state = SessionState.ENDING
            s.endReason = reason
        }
        s.fdGraceJob?.cancel()
        s.idleJob?.cancel()
        s.expiryJob?.cancel()
        s.spec.grantee?.let { pkg -> s.uris.forEach { runCatching { grants.revoke(pkg, it) } } }
        http?.closeSession(s.id)
        s.stopStreamer()
        runCatching { endListener?.onEnded(s, reason) }
        logger.log(s.id, "ended", reason.name)
        s.state = SessionState.ENDED
        sessions.remove(s.id)
        publish()
    }

    private fun publish() {
        _active.value = sessions.values.filter { it.state != SessionState.ENDED }.map {
            SessionInfo(it.id, it.spec.groupId, it.spec.item, it.spec.title, it.spec.playerLabel, it.spec.transport, it.state, it.spec.primary)
        }.sortedBy { it.id }
    }

    fun primaries(): List<ManagedSession> = sessions.values.filter { it.spec.primary && it.state != SessionState.ENDED }
}
