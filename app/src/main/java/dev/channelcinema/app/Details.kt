package dev.channelcinema.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import dev.channelcinema.core.database.toEntity
import dev.channelcinema.core.database.toModel
import dev.channelcinema.core.model.AppError
import dev.channelcinema.core.model.BlockReason
import dev.channelcinema.core.model.EndReason
import dev.channelcinema.core.model.PlayerId
import dev.channelcinema.core.model.VideoItem
import dev.channelcinema.core.model.WatchSource
import dev.channelcinema.core.players.InstalledPlayer
import dev.channelcinema.core.playback.PlayRequestResult
import dev.channelcinema.core.playback.PlaybackService
import dev.channelcinema.core.telegram.MessageClassifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

private fun blockedText(r: PlayRequestResult.Blocked): String = when (r.reason) {
    BlockReason.DELETED -> AppError.MessageDeleted.message
    BlockReason.PROTECTED, BlockReason.PROPERTIES_FAILED, BlockReason.SECRET -> AppError.Protected.message
    BlockReason.RESTRICTED -> r.text ?: "Restricted by Telegram"
    BlockReason.NOT_DOWNLOADABLE -> AppError.NotDownloadable.message
    BlockReason.UNKNOWN_SIZE -> "File size is unknown, can't stream."
    BlockReason.ACCESS_LOST -> "You no longer have access to this source."
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsScreen(graph: AppGraph, host: MainActivity, dest: Dest.Details, onBack: () -> Unit, onPlayBuiltIn: (Dest.Player) -> Unit) {
    val ctx = LocalContext.current
    val a by graph.accountId.collectAsState()
    val scope = rememberCoroutineScope()
    val item by graph.db.videos().observe(a, dest.chatId, dest.messageId).map { it?.toModel() }.collectAsState(null)
    val watch by graph.db.watch().observe(a, dest.chatId, dest.messageId).map { it?.toModel() }.collectAsState(null)
    var players by remember { mutableStateOf<List<InstalledPlayer>>(emptyList()) }
    var picker by remember { mutableStateOf(false) }
    var spaceNeed by remember { mutableStateOf<Triple<Long, Long, (() -> Unit)>?>(null) }
    var meteredAsk by remember { mutableStateOf<(() -> Unit)?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var bookmarks by remember { mutableStateOf<List<dev.channelcinema.core.model.Bookmark>>(emptyList()) }
    var manualTime by remember { mutableStateOf("") }
    var probeText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { players = graph.playback.discovery.discover() }
    LaunchedEffect(dest) {
        if (graph.db.videos().get(a, dest.chatId, dest.messageId) == null) {
            runCatching {
                val m = graph.td.send(TdApi.GetMessage(dest.chatId, dest.messageId))
                MessageClassifier.classify(a, m, graph.chats.chat(dest.chatId)?.hasProtectedContent == true)?.let { graph.db.videos().upsertAll(listOf(it.item.toEntity())) }
            }
        }
    }
    LaunchedEffect(dest) { graph.db.bookmarks().observeFor(a, dest.chatId, dest.messageId).collect { l -> bookmarks = l.map { it.toModel() } } }

    suspend fun play(v: VideoItem, player: InstalledPlayer?, startMs: Long, lowSpaceOk: Boolean = false) {
        val res = if (player == null) graph.playback.playBuiltIn(v) else graph.playback.playExternal(v, player, startMs, confirmedLowSpace = lowSpaceOk)
        when (res) {
            is PlayRequestResult.Ready -> host.launchExternal(res.intent, v, res.player.id, res.sessionId)
            is PlayRequestResult.BuiltIn -> onPlayBuiltIn(Dest.Player(res.sessionId, res.uri.toString(), res.item, startMs, res.eligibility.mimeType))
            is PlayRequestResult.Blocked -> message = blockedText(res)
            is PlayRequestResult.NeedSpace -> spaceNeed = Triple(res.need, res.free) { scope.launch { play(v, player, startMs, true) } }
            is PlayRequestResult.NeedMobileConfirm -> meteredAsk = { scope.launch { graph.playback.settings.allowMobileOnce = true; play(v, player, startMs) } }
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Details", maxLines = 1) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) }) { pad ->
        val v = item
        if (v == null) { Text("Loading\u2026", Modifier.padding(pad).padding(16.dp)); return@Scaffold }
        val resume = watch?.takeIf { it.positionMs > 30_000 && !it.completed }?.positionMs
        val start = resume ?: (if (v.startTimestamp > 0 && graph.prefs.getBoolean("honor_start", true)) v.startTimestamp * 1000L else 0L)
        val defaultPlayer = players.firstOrNull { it.id.id == graph.prefs.getString("default_player", null) }
        Column(Modifier.padding(pad).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(v.title, style = MaterialTheme.typography.headlineSmall)
            Text("${v.fileName.ifEmpty { v.title }} \u00B7 ${fmtSize(v.sizeBytes)} \u00B7 ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(v.date * 1000))}", style = MaterialTheme.typography.bodySmall)
            if (v.isProtected) Text(AppError.Protected.message, color = MaterialTheme.colorScheme.error)
            if (v.caption.isNotBlank()) Text(v.caption, maxLines = 8)
            val inApp = v.isProtected || defaultPlayer == null
            Button(onClick = { scope.launch { play(v, if (inApp) null else defaultPlayer, start) } }) { Text(if (resume != null) "Resume ${fmtDur(resume / 1000)}" else "Play") }
            if (resume != null) OutlinedButton(onClick = { scope.launch { play(v, if (inApp) null else defaultPlayer, 0) } }) { Text("Start over") }
            OutlinedButton(onClick = { picker = true }) { Text("Play with\u2026") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { scope.launch { graph.addToWatchLater(listOf(v.chatId to v.messageId)); Toast.makeText(ctx, "Added to Watch Later", Toast.LENGTH_SHORT).show() } }) { Text("Watch Later") }
                OutlinedButton(onClick = { scope.launch { graph.markWatched(a, v.chatId, v.messageId, watch?.completed != true) } }) { Text(if (watch?.completed == true) "Mark unwatched" else "Mark watched") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { scope.launch { graph.addToQueue(v.chatId, v.messageId); Toast.makeText(ctx, "Added to queue", Toast.LENGTH_SHORT).show() } }) { Text("Add to queue") }
                if (!v.isProtected) OutlinedButton(onClick = { scope.launch { graph.startDownload(v); Toast.makeText(ctx, "Download started", Toast.LENGTH_SHORT).show() } }) { Text("Download") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        runCatching { graph.td.send(TdApi.GetMessageLink(v.chatId, v.messageId, 0, 0, "", false, false)).link }.onSuccess { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) }
                    }
                }) { Text("Open in Telegram") }
                OutlinedButton(onClick = {
                    scope.launch { runCatching { graph.td.send(TdApi.GetMessageLink(v.chatId, v.messageId, 0, 0, "", false, false)).link }.onSuccess { (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", it)) } }
                }) { Text("Copy link") }
            }
            OutlinedButton(onClick = { scope.launch { probeText = graph.probe(v) } }) { Text("Probe media info") }
            probeText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text("Bookmarks", style = MaterialTheme.typography.titleMedium)
            bookmarks.forEach { b ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(
                        "${fmtDur(b.positionMs / 1000)} ${b.label}${if (b.stale) " (stale)" else ""}",
                        Modifier.weight(1f).clickable { scope.launch { play(v, if (inApp) null else defaultPlayer, b.positionMs) } }.padding(4.dp),
                    )
                    TextButton(onClick = { scope.launch { graph.db.bookmarks().delete(b.id) } }) { Text("Delete") }
                }
            }
            Row {
                androidx.compose.material3.OutlinedTextField(manualTime, { manualTime = it }, label = { Text("mm:ss") }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    val parts = manualTime.split(":").mapNotNull { it.toLongOrNull() }
                    val ms = (parts.fold(0L) { acc, p -> acc * 60 + p }) * 1000
                    scope.launch { graph.addBookmark(v, if (manualTime.isBlank()) (watch?.positionMs ?: 0) else ms); manualTime = "" }
                }) { Text("Add bookmark") }
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        if (picker) AlertDialog(onDismissRequest = { picker = false }, confirmButton = { TextButton(onClick = { picker = false }) { Text("Cancel") } }, title = { Text("Play with\u2026") }, text = {
            Column {
                TextButton(onClick = { picker = false; scope.launch { play(v, null, start) } }) { Text("Built-in player \u2014 exact resume, tracks, subtitles") }
                players.forEach { p ->
                    val caps by produceCaps(graph, p)
                    val enabled = !v.isProtected
                    Column(Modifier.clickable(enabled) {
                        picker = false
                        graph.prefs.edit().putString("default_player", p.id.id).apply()
                        scope.launch { play(v, p, start) }
                    }.padding(8.dp)) {
                        Text("${p.label} ${p.versionName ?: ""}", color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                        Text(caps?.let { c -> listOfNotNull(if (c.startPosition) "Resume \u2713" else null, if (c.reportsPosition) "Reports position \u2713" else null, if (c.playlist) "Playlist \u2713" else null, if (!c.verified) "unverified" else null).joinToString(" \u00B7 ") } ?: "", style = MaterialTheme.typography.labelSmall)
                        if (!enabled) Text("Protected \u2192 built-in only", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (players.isEmpty()) Text("No external players found.")
            }
        })
        spaceNeed?.let { (need, free, go) ->
            AlertDialog(onDismissRequest = { spaceNeed = null }, title = { Text("Low storage") }, text = { Text("This video may need up to ${fmtSize(need)} of temporary space; ${fmtSize(free)} free.") },
                confirmButton = { TextButton(onClick = { spaceNeed = null; go() }) { Text("Continue") } }, dismissButton = { TextButton(onClick = { spaceNeed = null }) { Text("Cancel") } })
        }
        meteredAsk?.let { go ->
            AlertDialog(onDismissRequest = { meteredAsk = null }, title = { Text("Stream on mobile data?") },
                confirmButton = { TextButton(onClick = { meteredAsk = null; go() }) { Text("Once") } },
                dismissButton = { Row { TextButton(onClick = { graph.settings.wifiOnly = false; graph.prefs.edit().putBoolean("wifi_only", false).apply(); meteredAsk = null; go() }) { Text("Always") }; TextButton(onClick = { meteredAsk = null }) { Text("Cancel") } } })
        }
    }
}

@Composable
private fun produceCaps(graph: AppGraph, p: InstalledPlayer) = androidx.compose.runtime.produceState<dev.channelcinema.core.players.Capabilities?>(null, p) { value = graph.playback.effective(p) }

@UnstableApi
@Composable
fun BasicPlayerScreen(graph: AppGraph, d: Dest.Player, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val a by graph.accountId.collectAsState()
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var askResume by remember { mutableStateOf(d.startMs > 30_000 && graph.prefs.getBoolean("resume_prompt", true)) }
    var started by remember { mutableStateOf(false) }
    val activity = ctx as? android.app.Activity

    DisposableEffect(d.item.isProtected) {
        if (d.item.isProtected) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    DisposableEffect(Unit) {
        val future = MediaController.Builder(ctx, SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))).buildAsync()
        future.addListener({ controller = runCatching { future.get() }.getOrNull() }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            controller?.let { c ->
                val pos = c.currentPosition; val dur = c.duration.takeIf { it > 0 }
                graph.scope.launch { graph.savePosition(d.item, pos, dur) }
                c.stop(); c.release()
            }
            MediaController.releaseFuture(future)
            graph.playback.sessions.endSession(d.sessionId, EndReason.USER_STOP)
        }
    }
    fun begin(c: MediaController, at: Long) {
        if (started) return
        started = true
        val mime = when { d.mime.contains("matroska") -> MimeTypes.APPLICATION_MATROSKA; d.mime.contains("mp4") -> MimeTypes.VIDEO_MP4; d.mime.contains("webm") -> MimeTypes.VIDEO_WEBM; else -> null }
        c.setMediaItem(MediaItem.Builder().setUri(d.uri).setMimeType(mime).setCustomCacheKey(d.item.mediaKey)
            .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(d.item.title).build()).build())
        c.prepare(); if (at > 0) c.seekTo(at); c.play()
    }
    val c = controller
    LaunchedEffect(c, askResume) { if (c != null && !askResume) begin(c, d.startMs) }
    LaunchedEffect(c) {
        while (c != null) {
            delay(10_000)
            if (c.isPlaying) graph.savePosition(d.item, c.currentPosition, c.duration.takeIf { it > 0 })
        }
    }
    LaunchedEffect(c) {
        c ?: return@LaunchedEffect
        c.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (!isPlaying) graph.scope.launch { graph.savePosition(d.item, c.currentPosition, c.duration.takeIf { it > 0 }) } }
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) { Toast.makeText(ctx, "This device can't play this file: ${e.errorCodeName}", Toast.LENGTH_LONG).show() }
        })
    }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
        AndroidView(factory = { PlayerView(it).apply { player = c; useController = true } }, update = { it.player = c }, modifier = Modifier.fillMaxSize())
        IconButton(onClick = onClose, Modifier.padding(top = 32.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = androidx.compose.ui.graphics.Color.White) }
    }
    if (askResume && c != null) AlertDialog(onDismissRequest = {}, title = { Text("Resume from ${fmtDur(d.startMs / 1000)}?") },
        confirmButton = { TextButton(onClick = { askResume = false }) { Text("Resume") } },
        dismissButton = { TextButton(onClick = { askResume = false; begin(c, 0) }) { Text("Start over") } })
}
