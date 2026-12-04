package dev.channelcinema.app

import android.app.PictureInPictureParams
import android.content.ComponentName
import android.os.Build
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.channelcinema.core.database.toModel
import dev.channelcinema.core.model.EndReason
import dev.channelcinema.core.model.VideoItem
import dev.channelcinema.core.playback.PlayRequestResult
import dev.channelcinema.core.playback.PlaybackService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 3f)

@UnstableApi
@Composable
fun PlayerScreen(graph: AppGraph, d: Dest.Player, onClose: () -> Unit, onReplace: (Dest.Player) -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as? ComponentActivity
    val a by graph.accountId.collectAsState()
    val scope = rememberCoroutineScope()
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var askResume by remember { mutableStateOf(d.startMs > 30_000 && graph.prefs.getBoolean("resume_prompt", true)) }
    var started by remember { mutableStateOf(false) }
    var speedMenu by remember { mutableStateOf(false) }
    var aspectMenu by remember { mutableStateOf(false) }
    var sleepMenu by remember { mutableStateOf(false) }
    var resize by remember { mutableStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var inPip by remember { mutableStateOf(false) }
    var sleepEnd by remember { mutableStateOf<Long?>(null) }
    var sleepAtItemEnd by remember { mutableStateOf(false) }
    var nextUp by remember { mutableStateOf<VideoItem?>(null) }
    var nextDismissed by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf<String?>(null) }
    var width by remember { mutableStateOf(1) }
    var height by remember { mutableStateOf(1) }
    var jump by remember { mutableStateOf(false) }
    var jumpText by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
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
    DisposableEffect(activity) {
        val l = Consumer<androidx.core.app.PictureInPictureModeChangedInfo> { inPip = it.isInPictureInPictureMode }
        activity?.addOnPictureInPictureModeChangedListener(l)
        onDispose { activity?.removeOnPictureInPictureModeChangedListener(l) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller) {
        val obs = LifecycleEventObserver { _, e ->
            val c = controller ?: return@LifecycleEventObserver
            when (e) {
                Lifecycle.Event.ON_STOP -> if (activity?.isInPictureInPictureMode != true) {
                    if (graph.prefs.getBoolean("background_audio", false)) {
                        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
                    } else c.pause()
                }
                Lifecycle.Event.ON_START -> c.trackSelectionParameters = c.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).build()
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    fun begin(c: MediaController, at: Long) {
        if (started) return
        started = true
        val mime = when {
            d.mime.contains("matroska") -> MimeTypes.APPLICATION_MATROSKA
            d.mime.contains("mp4") -> MimeTypes.VIDEO_MP4
            d.mime.contains("webm") -> MimeTypes.VIDEO_WEBM
            else -> null
        }
        c.setMediaItem(MediaItem.Builder().setUri(d.uri).setMimeType(mime).setCustomCacheKey(d.item.mediaKey).setMediaMetadata(MediaMetadata.Builder().setTitle(d.item.title).build()).build())
        c.setPlaybackSpeed(graph.prefs.getFloat("speed_$a", 1f))
        c.prepare(); if (at > 0) c.seekTo(at); c.play()
    }
    val c = controller
    LaunchedEffect(c, askResume) { if (c != null && !askResume) begin(c, d.startMs) }

    LaunchedEffect(c) {
        c ?: return@LaunchedEffect
        c.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) graph.scope.launch { graph.savePosition(d.item, c.currentPosition, c.duration.takeIf { it > 0 }) }
                if (isPlaying && Build.VERSION.SDK_INT >= 31) activity?.setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(true).build())
            }
            override fun onPlayerError(e: PlaybackException) {
                val codec = e.cause?.message ?: e.errorCodeName
                Toast.makeText(ctx, "This device can't play this file: $codec", Toast.LENGTH_LONG).show()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && sleepAtItemEnd) { c.pause(); sleepAtItemEnd = false }
            }
        })
        while (true) {
            delay(1000)
            if (c.isPlaying && (c.currentPosition / 1000) % 10L == 0L) graph.savePosition(d.item, c.currentPosition, c.duration.takeIf { it > 0 })
            sleepEnd?.let { if (System.currentTimeMillis() >= it) { c.pause(); sleepEnd = null; flash = "Sleep timer: paused" } }
            val dur = c.duration
            if (dur > 0 && dur - c.currentPosition in 1..10_000 && nextUp == null && !nextDismissed) {
                val q = graph.db.queue().all(a).firstOrNull { it.messageId != d.item.messageId }
                nextUp = q?.let { graph.db.videos().get(a, it.chatId, it.messageId)?.toModel() }
            }
        }
    }
    LaunchedEffect(flash) { if (flash != null) { delay(1500); flash = null } }

    fun playNext(v: VideoItem) {
        scope.launch {
            graph.db.queue().replace(a, graph.db.queue().all(a).filter { it.messageId != v.messageId }.mapIndexed { i, q -> q.copy(position = i) })
            when (val r = graph.playback.playBuiltIn(v)) {
                is PlayRequestResult.BuiltIn -> onReplace(Dest.Player(r.sessionId, r.uri.toString(), r.item, 0, r.eligibility.mimeType))
                else -> Toast.makeText(ctx, "Next item isn't available", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(c) {
            detectTapGestures(onDoubleTap = { o ->
                val p = c ?: return@detectTapGestures
                val step = graph.prefs.getInt("double_tap_s", 10) * 1000L
                if (o.x < width / 2f) p.seekTo((p.currentPosition - step).coerceAtLeast(0)) else p.seekTo(p.currentPosition + step)
                flash = if (o.x < width / 2f) "-${step / 1000}s" else "+${step / 1000}s"
            })
        }.pointerInput(c) {
            var mode = 0
            var startPos = 0L
            var dx = 0f
            var left = false
            detectDragGestures(
                onDragStart = { o -> mode = 0; dx = 0f; startPos = c?.currentPosition ?: 0L; left = o.x < width / 2f },
                onDrag = { change, drag ->
                    val p = c ?: return@detectDragGestures
                    if (mode == 0) mode = if (kotlin.math.abs(drag.x) > kotlin.math.abs(drag.y)) 1 else 2
                    change.consume()
                    if (mode == 1) {
                        dx += drag.x
                        val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                        val target = (startPos + (dx / width * 120_000f).toLong()).coerceIn(0, dur)
                        flash = "${if (target >= startPos) "\u25B6" else "\u25C0"} ${fmtDur(target / 1000)}"
                    } else if (left) {
                        val lp = activity?.window?.attributes ?: return@detectDragGestures
                        val cur = if (lp.screenBrightness < 0) 0.5f else lp.screenBrightness
                        lp.screenBrightness = (cur - drag.y / height).coerceIn(0.01f, 1f)
                        activity.window.attributes = lp
                        flash = "Brightness ${(lp.screenBrightness * 100).toInt()}%"
                    } else {
                        val am = ctx.getSystemService(android.media.AudioManager::class.java)
                        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                        val v = (am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) - drag.y / height * max * 1.5f).toInt().coerceIn(0, max)
                        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0)
                        flash = "Volume ${v * 100 / max}%"
                    }
                },
                onDragEnd = {
                    val p = c
                    if (mode == 1 && p != null) {
                        val dur = p.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                        p.seekTo((startPos + (dx / width * 120_000f).toLong()).coerceIn(0, dur))
                    }
                },
            )
        }.onSizeChanged { width = it.width; height = it.height },
    ) {
        AndroidView(
            factory = { PlayerView(it).apply { player = c; useController = true; setShowSubtitleButton(true) } },
            update = { it.player = c; it.resizeMode = resize; it.useController = !inPip },
            modifier = Modifier.fillMaxSize(),
        )
        if (!inPip) {
            Row(Modifier.padding(top = 32.dp).align(Alignment.TopStart)) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                TextButton(onClick = { speedMenu = true }) { Text("${c?.playbackParameters?.speed ?: 1f}\u00D7", color = Color.White) }
                TextButton(onClick = { jumpText = ""; jump = true }) { Text("Go to", color = Color.White) }
                TextButton(onClick = { aspectMenu = true }) { Text("Aspect", color = Color.White) }
                TextButton(onClick = { sleepMenu = true }) { Text("Sleep", color = Color.White) }
                TextButton(onClick = { c?.let { p -> scope.launch { graph.addBookmark(d.item, p.currentPosition); flash = "Bookmarked" } } }) { Text("Bookmark", color = Color.White) }
                TextButton(onClick = {
                    val ar = c?.videoSize?.takeIf { it.width > 0 && it.height > 0 }?.let { Rational(it.width, it.height) } ?: Rational(16, 9)
                    val clamped = if (ar.toFloat() > 2.39f) Rational(239, 100) else if (ar.toFloat() < 0.4184f) Rational(100, 239) else ar
                    activity?.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(clamped).build())
                }) { Text("PiP", color = Color.White) }
                DropdownMenu(speedMenu, { speedMenu = false }) {
                    SPEEDS.forEach { s -> DropdownMenuItem(text = { Text("${s}\u00D7") }, onClick = { c?.setPlaybackSpeed(s); graph.prefs.edit().putFloat("speed_$a", s).apply(); speedMenu = false }) }
                }
                DropdownMenu(aspectMenu, { aspectMenu = false }) {
                    listOf("Fit" to AspectRatioFrameLayout.RESIZE_MODE_FIT, "Fill" to AspectRatioFrameLayout.RESIZE_MODE_FILL, "Zoom" to AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
                        .forEach { (n, m) -> DropdownMenuItem(text = { Text(n) }, onClick = { resize = m; aspectMenu = false }) }
                }
                DropdownMenu(sleepMenu, { sleepMenu = false }) {
                    DropdownMenuItem(text = { Text("Off") }, onClick = { sleepEnd = null; sleepAtItemEnd = false; sleepMenu = false })
                    DropdownMenuItem(text = { Text("End of item") }, onClick = { sleepAtItemEnd = true; sleepMenu = false })
                    listOf(15, 30, 60).forEach { m -> DropdownMenuItem(text = { Text("$m minutes") }, onClick = { sleepEnd = System.currentTimeMillis() + m * 60_000L; sleepMenu = false }) }
                }
            }
            flash?.let { Text(it, Modifier.align(Alignment.Center).background(Color(0x99000000)).padding(8.dp), color = Color.White) }
            nextUp?.let { n ->
                if (!nextDismissed) Column(Modifier.align(Alignment.BottomEnd).padding(24.dp).background(Color(0xCC000000)).padding(12.dp)) {
                    Text("Next: ${n.title} in 10s", color = Color.White, maxLines = 1)
                    Row { TextButton(onClick = { playNext(n) }) { Text("Play now") }; TextButton(onClick = { nextDismissed = true; nextUp = null }) { Text("Cancel") } }
                }
            }
        }
    }
    LaunchedEffect(nextUp) {
        val n = nextUp ?: return@LaunchedEffect
        c ?: return@LaunchedEffect
        while (!nextDismissed && c.playbackState != Player.STATE_ENDED) delay(500)
        if (!nextDismissed) playNext(n)
    }
    if (jump) AlertDialog(
        onDismissRequest = { jump = false }, title = { Text("Go to time") },
        text = { androidx.compose.material3.OutlinedTextField(jumpText, { jumpText = it }, label = { Text("h:mm:ss, mm:ss or seconds") }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = {
                val parts = jumpText.trim().split(":").map { it.toLongOrNull() }
                if (parts.isNotEmpty() && parts.all { it != null } && parts.size <= 3) c?.seekTo(parts.fold(0L) { acc, p -> acc * 60 + p!! } * 1000)
                jump = false
            }) { Text("Go") }
        },
    )
    if (askResume && c != null) AlertDialog(onDismissRequest = {}, title = { Text("Resume from ${fmtDur(d.startMs / 1000)}?") },
        confirmButton = { TextButton(onClick = { askResume = false }) { Text("Resume") } },
        dismissButton = { TextButton(onClick = { askResume = false; begin(c, 0) }) { Text("Start over") } })
}
