package dev.channelcinema.core.playback

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import dev.channelcinema.core.database.AppDatabase
import dev.channelcinema.core.database.StreamCacheEntity
import dev.channelcinema.core.database.WatchStateEntity
import dev.channelcinema.core.database.toEntity
import dev.channelcinema.core.model.BlockReason
import dev.channelcinema.core.model.Eligibility
import dev.channelcinema.core.model.EndReason
import dev.channelcinema.core.model.MediaRules
import dev.channelcinema.core.model.PlayerId
import dev.channelcinema.core.model.TransportKind
import dev.channelcinema.core.model.VideoItem
import dev.channelcinema.core.model.WatchSource
import dev.channelcinema.core.players.ObservedCapabilities
import dev.channelcinema.core.players.EffectiveCapabilities
import dev.channelcinema.core.players.InstalledPlayer
import dev.channelcinema.core.players.LaunchRequest
import dev.channelcinema.core.players.PlayerAdapters
import dev.channelcinema.core.players.PlayerDiscovery
import dev.channelcinema.core.players.PlayerOutcome
import dev.channelcinema.core.players.SubtitleRef
import dev.channelcinema.core.streaming.CacheEntry
import dev.channelcinema.core.streaming.CachePolicy
import dev.channelcinema.core.streaming.FileUpstream
import dev.channelcinema.core.streaming.StreamingConfig
import dev.channelcinema.core.streaming.TdFileStreamer
import dev.channelcinema.core.telegram.EligibilityChecker
import dev.channelcinema.core.telegram.TdFileUpstream
import dev.channelcinema.core.telegram.TdGateway
import dev.channelcinema.core.transport.content.StreamRegistryHolder
import dev.channelcinema.core.transport.content.StreamUris
import dev.channelcinema.core.transport.http.LoopbackServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

sealed interface PlayRequestResult {
    data class Ready(val intent: Intent, val sessionId: String, val player: InstalledPlayer) : PlayRequestResult
    data class BuiltIn(val sessionId: String, val uri: Uri, val eligibility: Eligibility, val item: VideoItem) : PlayRequestResult
    data class Blocked(val reason: BlockReason, val text: String?) : PlayRequestResult
    data class NeedSpace(val need: Long, val free: Long) : PlayRequestResult
    data class NeedMobileConfirm(val dummy: Unit = Unit) : PlayRequestResult
}

class PlaybackSettings(
    var wifiOnly: Boolean = false,
    var allowMobileOnce: Boolean = false,
    var keepCacheMode: CachePolicy.Mode = CachePolicy.Mode.KEEP,
    var cacheMaxBytes: Long = 4L shl 30,
    var transportOverride: Map<PlayerId, TransportKind> = emptyMap(),
)

/**
 * Optional factory injected from the app layer.
 * Returns a bot-backed [FileUpstream] for the given file, or null to fall back to TDLib.
 * Called synchronously from [PlaybackCoordinator.streamerFor]; must not block.
 */
fun interface BotUpstreamProvider {
    fun get(file: TdApi.File, chatId: Long, messageId: Long): FileUpstream?
}

/** Ties eligibility, sessions, transports and player adapters together (§8.4). */
class PlaybackCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val gateway: TdGateway,
    private val db: AppDatabase,
    private val eligibility: EligibilityChecker,
    val config: StreamingConfig,
    val settings: PlaybackSettings,
    private val isMetered: () -> Boolean,
    private val accountId: () -> Long,
    private val logSink: (String, String, String) -> Unit,
    botUpstreamProvider: BotUpstreamProvider? = null,
) {
    /** Mutable so the app layer can swap it in after engine initialization. */
    @Volatile var botProvider: BotUpstreamProvider? = botUpstreamProvider
    private val files = ConcurrentHashMap<Int, TdApi.File>()
    private val streamers = ConcurrentHashMap<Int, TdFileStreamer>()
    private val openedMessages = Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())
    val http = LoopbackServer(resolver = { sessions.find(it) })
    private val authority = "${context.packageName}.stream"
    val discovery = PlayerDiscovery(context)

    val sessions: SessionManager = SessionManager(
        scope = scope,
        config = config,
        grants = object : GrantController {
            override fun grant(packageName: String, uriString: String) =
                context.grantUriPermission(packageName, Uri.parse(uriString), Intent.FLAG_GRANT_READ_URI_PERMISSION)

            override fun revoke(packageName: String, uriString: String) =
                context.revokeUriPermission(packageName, Uri.parse(uriString), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
        logger = { id, ev, d -> logSink(id, ev, d) },
        http = object : HttpControl { override fun closeSession(sessionId: String) = http.closeSession(sessionId) },
    ) { s -> streamerFor(s) }

    init {
        StreamRegistryHolder.resolver = sessions
        sessions.endListener = SessionEndListener { s, _ -> onSessionEnded(s) }
    }

    private fun streamerFor(s: ManagedSession): TdFileStreamer = synchronized(streamers) {
        val fileId = s.spec.fileId
        streamers[fileId]?.let { return it.retain() }
        val file = files[fileId] ?: error("no file for $fileId")
        val upstream: FileUpstream = botProvider?.get(file, s.spec.item.chatId, s.spec.item.messageId)
            ?: TdFileUpstream(gateway, scope, file) {
                runCatching {
                    val m = gateway.send(TdApi.GetMessage(s.spec.item.chatId, s.spec.item.messageId))
                    eligibilityFileId(m)
                }.getOrNull()
            }
        val item = s.spec.item
        val dur = null as Int?
        TdFileStreamer(upstream, s.spec.length, s.spec.mimeType, s.spec.displayName, config, dur, isMetered).also {
            streamers[fileId] = it
        }.retain()
    }

    private fun eligibilityFileId(m: TdApi.Message): Int? =
        dev.channelcinema.core.telegram.MessageClassifier.classify(accountId(), m)?.file?.id

    private fun onSessionEnded(s: ManagedSession) {
        val fileId = s.spec.fileId
        scope.launch {
            val st = streamers[fileId]
            val bytes = st?.snapshot()?.downloadedBytes ?: 0L
            synchronized(streamers) { if (st != null && st.snapshot().openReaders == 0) streamers.remove(fileId) }
            db.streamCache().upsert(StreamCacheEntity(accountId(), fileId, s.spec.mediaKey, bytes, System.currentTimeMillis()))
            if (settings.keepCacheMode == CachePolicy.Mode.DELETE_ON_STOP) {
                runCatching { gateway.send(TdApi.DeleteFile(fileId)) }
                db.streamCache().delete(accountId(), fileId)
            } else runCatching { runCacheJanitor() }
        }
    }

    /** Applies the cache policy to everything not protected by an active session or a download. */
    suspend fun runCacheJanitor() {
        val a = accountId()
        val protectedIds = (db.downloads().fileIds(a) + sessions.primaries().map { it.spec.fileId }).toSet()
        val entries = db.streamCache().all(a).map { CacheEntry(it.fileId, it.mediaKey, it.bytes, it.lastUsedAt) }
        CachePolicy.select(entries, System.currentTimeMillis(), config, settings.keepCacheMode, settings.cacheMaxBytes, protectedIds).forEach {
            runCatching { gateway.send(TdApi.DeleteFile(it.fileId)) }
            db.streamCache().delete(a, it.fileId)
        }
    }

    fun freeBytes(): Long = StatFs(context.filesDir.absolutePath).availableBytes

    suspend fun effective(p: InstalledPlayer): dev.channelcinema.core.players.Capabilities {
        val adapter = discovery.adapterFor(p)
        val documented = adapter.contract(p)
        val observed = db.capabilities().get(p.packageName, p.versionCode)?.let { ObservedCapabilities.fromJson(it.flagsJson, it.transportResultsJson) }
        return EffectiveCapabilities.resolve(documented, observed)
    }

    /** Eligibility → preflight → session → intent. */
    suspend fun playExternal(
        item: VideoItem, player: InstalledPlayer, startMs: Long?, subtitles: List<SubtitleRef> = emptyList(),
        confirmedLowSpace: Boolean = false,
    ): PlayRequestResult {
        val r = eligibility.check(item)
        val e = r.eligibility
        if (r.mediaReplaced) r.classified?.let { db.videos().upsertAll(listOf(it.item.toEntity())) }
        if (!e.externalAllowed) return PlayRequestResult.Blocked(e.blockReason ?: BlockReason.PROTECTED, e.restrictionText)
        val file = r.classified!!.file
        files[file.id] = file
        val need = (e.length - file.local.downloadedSize).coerceAtLeast(0) + config.diskReservePause
        val free = freeBytes()
        if (!confirmedLowSpace && free < need) return PlayRequestResult.NeedSpace(need, free)
        if (settings.wifiOnly && isMetered() && !settings.allowMobileOnce) return PlayRequestResult.NeedMobileConfirm()
        settings.allowMobileOnce = false

        runCatching { runCacheJanitor() }
        StreamService.start(context)
        val caps = effective(player)
        val transport = settings.transportOverride[player.id] ?: caps.preferredTransport
        val spec = SessionSpec(
            accountId(), item.key, file.id, e.mediaKey, e.length, e.mimeType, e.displayName, item.title, item.date * 1000,
            transport, player.packageName, player.label, groupId = item.key.toString(),
        )
        val token = arrayOfNulls<String>(1)
        val session = sessions.issue(spec) { id, tok ->
            token[0] = tok
            listOf(urlFor(transport, id, tok, e.displayName).toString())
        }
        val uri = Uri.parse(session.uris.first())
        markOpened(item.chatId, item.messageId)
        val req = LaunchRequest(uri, e.mimeType, item.title, e.displayName, e.length, startMs, subtitles, transport = transport)
        val intent = discovery.adapterFor(player).buildIntent(req, player)
        return PlayRequestResult.Ready(intent, session.id, player)
    }

    private fun urlFor(t: TransportKind, id: String, token: String, name: String): Uri =
        if (t == TransportKind.HTTP) Uri.parse("http://127.0.0.1:${http.start()}/v1/$id/$token/${LoopbackServer.encodeSegment(name)}")
        else StreamUris.build(authority, id, token, name)

    /** Built-in playback: a tgstream:// session on the same streamer machinery. */
    suspend fun playBuiltIn(item: VideoItem, fileOverride: TdApi.File? = null): PlayRequestResult {
        val r = eligibility.check(item)
        val e = r.eligibility
        if (!e.inAppAllowed) return PlayRequestResult.Blocked(e.blockReason ?: BlockReason.DELETED, e.restrictionText)
        val file = fileOverride ?: r.classified!!.file
        files[file.id] = file
        runCatching { runCacheJanitor() }
        val spec = SessionSpec(
            accountId(), item.key, file.id, e.mediaKey, file.size.takeIf { it > 0 } ?: e.length, e.mimeType, e.displayName, item.title,
            item.date * 1000, TransportKind.BUILT_IN, null, "Built-in", groupId = "builtin-" + item.key, primary = false,
        )
        val s = sessions.issue(spec)
        markOpened(item.chatId, item.messageId)
        return PlayRequestResult.BuiltIn(s.id, TgStreamUri.build(s.id, s.token), e, r.classified?.item ?: item)
    }

    suspend fun onExternalResult(item: VideoItem, player: PlayerId, sessionId: String, resultCode: Int, data: Intent?): PlayerOutcome {
        val adapter = PlayerAdapters.forId(player) ?: return PlayerOutcome.NoResult
        val outcome = adapter.parseResult(resultCode, data)
        val now = System.currentTimeMillis()
        val old = db.watch().get(item.accountId, item.chatId, item.messageId)
        if (outcome is PlayerOutcome.Stopped) {
            val pos = outcome.positionMs
            val dur = outcome.durationMs ?: item.durationSec?.let { it * 1000L }
            if (pos != null) {
                val threshold = dur?.let { maxOf(30_000L, it / 20) } ?: 30_000L
                val completed = outcome.completed || (dur != null && pos >= dur - threshold)
                db.watch().upsert(WatchStateEntity(item.accountId, item.chatId, item.messageId, item.mediaKey, if (completed) 0 else pos, dur, completed, WatchSource.EXTERNAL_RESULT, player.id, now, now))
            } else if (outcome.completed) {
                db.watch().upsert(WatchStateEntity(item.accountId, item.chatId, item.messageId, item.mediaKey, 0, old?.durationMs, true, WatchSource.EXTERNAL_RESULT, player.id, now, now))
            } else old?.let { db.watch().upsert(it.copy(lastPlayedAt = now)) }
        } else old?.let { db.watch().upsert(it.copy(lastPlayedAt = now)) }
        sessions.onPlayerResult(sessionId)
        return outcome
    }

    private fun markOpened(chatId: Long, messageId: Long) {
        val key = chatId xor (messageId shl 32)
        if (openedMessages.add(key)) scope.launch { runCatching { gateway.send(TdApi.OpenMessageContent(chatId, messageId)) } }
    }

    fun stopAll() = sessions.endAll(EndReason.USER_STOP)

    fun mimeFor(item: VideoItem) = MediaRules.mimeFor(item.mimeType, item.fileName.ifEmpty { "v.${item.ext}" })
}
