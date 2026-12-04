package dev.channelcinema.core.players

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.os.Parcelable
import dev.channelcinema.core.model.PlayerId
import dev.channelcinema.core.model.TransportKind

private fun both() = listOf(TransportKind.HTTP, TransportKind.CONTENT)

/**
 * Common intent shape. Never adds FLAG_ACTIVITY_NEW_TASK: the caller would get RESULT_CANCELED immediately.
 * A ClipData carries every URI so the read grant covers subtitles and queued items too.
 */
private fun baseIntent(req: LaunchRequest, mime: String, pkg: String?): Intent {
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(req.uri, mime)
    if (pkg != null) intent.setPackage(pkg)
    val uris = IntentFlags.allUris(req)
    intent.clipData = ClipData.newRawUri("stream", uris.first()).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return intent
}

private fun Intent.longOrNull(key: String): Long? = if (hasExtra(key)) getLongExtra(key, -1L).takeIf { it >= 0 } else null

private fun Intent.intAsLongOrNull(key: String): Long? = if (hasExtra(key)) getIntExtra(key, -1).takeIf { it >= 0 }?.toLong() else null

class VlcAdapter : PlayerAdapter {
    override val id = PlayerId.VLC
    override val packages = listOf("org.videolan.vlc")

    override fun contract(installed: InstalledPlayer?) = Capabilities(
        startPosition = true, reportsPosition = true, reportsCompletion = false, playlist = false, subtitles = true, title = true,
        transports = both(), preferredTransport = TransportKind.HTTP,
    )

    override fun buildIntent(req: LaunchRequest, installed: InstalledPlayer?): Intent {
        val i = baseIntent(req, req.mime, installed?.packageName ?: packages.first())
        i.putExtra("title", req.title)
        val start = req.startPositionMs
        if (start != null && start > 0) i.putExtra("position", start) else i.putExtra("from_start", true)
        req.subtitles.firstOrNull()?.let { i.putExtra("subtitles_location", it.uri.toString()) }
        return i
    }

    override fun parseResult(resultCode: Int, data: Intent?): PlayerOutcome {
        val kindByCode = mapOf(
            0 to PlayerErrorKind.INCOMPATIBLE_CPU, 2 to PlayerErrorKind.CONNECTION, 3 to PlayerErrorKind.PLAYBACK,
            4 to PlayerErrorKind.HARDWARE_ACCELERATION, 5 to PlayerErrorKind.VIDEO_TRACK_LOST,
        )
        if (resultCode == Activity.RESULT_OK) {
            val pos = data?.longOrNull("extra_position")
            val dur = data?.longOrNull("extra_duration")
            return PlayerOutcome.Stopped(pos, dur, completed = false, playedUri = data?.data)
        }
        // 0 is also Android's RESULT_CANCELED (user pressed Back); only VLC's own result intent makes it an error.
        if (resultCode == 0 && data?.data == null && data?.action == null) return PlayerOutcome.NoResult
        return kindByCode[resultCode]?.let { PlayerOutcome.Failed(it, resultCode) } ?: PlayerOutcome.Failed(PlayerErrorKind.UNKNOWN, resultCode)
    }
}

/** MX Player free and Pro share a contract but have different activity classes; always set the class explicitly. */
class MxAdapter(override val id: PlayerId) : PlayerAdapter {
    init {
        require(id == PlayerId.MX_FREE || id == PlayerId.MX_PRO)
    }

    override val packages = listOf(id.packageName!!)
    private val activity = if (id == PlayerId.MX_FREE) "com.mxtech.videoplayer.ad.ActivityScreen" else "com.mxtech.videoplayer.ActivityScreen"

    override fun contract(installed: InstalledPlayer?) = Capabilities(
        startPosition = true, reportsPosition = true, reportsCompletion = true, playlist = true, subtitles = true, title = true,
        transports = both(), preferredTransport = TransportKind.HTTP,
    )

    override fun buildIntent(req: LaunchRequest, installed: InstalledPlayer?): Intent {
        val i = baseIntent(req, req.mime, null)
        i.setClassName(id.packageName!!, activity)
        i.putExtra("return_result", true)
        i.putExtra("title", req.title)
        i.putExtra("filename", req.displayName)
        i.putExtra("size", req.sizeBytes)
        i.putExtra("secure_uri", true)
        req.startPositionMs?.takeIf { it > 0 }?.let { i.putExtra("position", it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
        if (req.subtitles.isNotEmpty()) {
            i.putExtra("subs", req.subtitles.map { it.uri }.toTypedArray<Parcelable>())
            i.putExtra("subs.name", req.subtitles.map { it.name }.toTypedArray())
            i.putExtra("subs.filename", req.subtitles.map { it.fileName }.toTypedArray())
            i.putExtra("subs.enable", arrayOf<Parcelable>(req.subtitles.first().uri))
        }
        if (req.playlist.isNotEmpty()) {
            val list = listOf(QueuedUri(req.uri, req.title, req.displayName, req.sizeBytes)) + req.playlist.filter { it.uri != req.uri }
            i.putExtra("video_list", list.map { it.uri }.toTypedArray<Parcelable>())
            i.putExtra("video_list.name", list.map { it.title }.toTypedArray())
            i.putExtra("video_list.filename", list.map { it.fileName }.toTypedArray())
            i.putExtra("video_list.size", list.map { it.sizeBytes }.toLongArray())
            i.putExtra("video_list_is_explicit", true)
        }
        return i
    }

    override fun parseResult(resultCode: Int, data: Intent?): PlayerOutcome = parseMxStyle(resultCode, data)
}

internal fun parseMxStyle(resultCode: Int, data: Intent?): PlayerOutcome = when (resultCode) {
    Activity.RESULT_OK -> {
        val endBy = data?.getStringExtra("end_by")
        val pos = data?.intAsLongOrNull("position")
        val dur = data?.intAsLongOrNull("duration")
        // Position and duration are absent when playback completed.
        PlayerOutcome.Stopped(pos, dur, completed = endBy == "playback_completion" || (pos == null && endBy != "user"), playedUri = data?.data)
    }
    Activity.RESULT_CANCELED -> PlayerOutcome.CanceledBeforeStart
    Activity.RESULT_FIRST_USER -> PlayerOutcome.Failed(PlayerErrorKind.PLAYBACK, resultCode)
    else -> PlayerOutcome.Failed(PlayerErrorKind.UNKNOWN, resultCode)
}

class MpvAdapter : PlayerAdapter {
    override val id = PlayerId.MPV
    override val packages = listOf("is.xyz.mpv")

    override fun contract(installed: InstalledPlayer?) = Capabilities(
        startPosition = true, reportsPosition = true, reportsCompletion = true, playlist = false, subtitles = true, title = false,
        transports = both(), preferredTransport = TransportKind.HTTP,
    )

    override fun buildIntent(req: LaunchRequest, installed: InstalledPlayer?): Intent {
        // mpv needs video/any to accept an http URL.
        val mime = if (req.transport == TransportKind.HTTP) "video/any" else req.mime
        val i = baseIntent(req, mime, installed?.packageName ?: packages.first())
        req.startPositionMs?.takeIf { it > 0 }?.let { i.putExtra("position", it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
        if (req.subtitles.isNotEmpty()) {
            i.putExtra("subs", req.subtitles.map { it.uri }.toTypedArray<Parcelable>())
            i.putExtra("subs.enable", arrayOf<Parcelable>(req.subtitles.first().uri))
        }
        return i
    }

    override fun parseResult(resultCode: Int, data: Intent?): PlayerOutcome = when (resultCode) {
        Activity.RESULT_OK -> {
            val pos = data?.intAsLongOrNull("position")
            val dur = data?.intAsLongOrNull("duration")
            // Both extras are missing when playback finished normally.
            PlayerOutcome.Stopped(pos, dur, completed = pos == null, playedUri = data?.data)
        }
        Activity.RESULT_CANCELED -> PlayerOutcome.CanceledBeforeStart
        else -> PlayerOutcome.Failed(PlayerErrorKind.UNKNOWN, resultCode)
    }
}

/** Treated as MX-compatible but unverified until the Test Lab confirms it. */
class JustPlayerAdapter : PlayerAdapter {
    override val id = PlayerId.JUST
    override val packages = listOf("com.brouken.player")

    override fun contract(installed: InstalledPlayer?) = Capabilities(
        startPosition = true, reportsPosition = true, reportsCompletion = false, playlist = false, subtitles = true, title = true,
        transports = both(), preferredTransport = TransportKind.HTTP, verified = false,
    )

    override fun buildIntent(req: LaunchRequest, installed: InstalledPlayer?): Intent {
        val i = baseIntent(req, req.mime, installed?.packageName ?: packages.first())
        i.putExtra("return_result", true)
        i.putExtra("title", req.title)
        req.startPositionMs?.takeIf { it > 0 }?.let { i.putExtra("position", it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
        if (req.subtitles.isNotEmpty()) i.putExtra("subs", req.subtitles.map { it.uri }.toTypedArray<Parcelable>())
        return i
    }

    override fun parseResult(resultCode: Int, data: Intent?): PlayerOutcome = parseMxStyle(resultCode, data)
}

/** Any other app that resolves ACTION_VIEW for video; no result contract and no start position. */
class GenericAdapter(private val pkg: String? = null) : PlayerAdapter {
    override val id = PlayerId.GENERIC
    override val packages = listOfNotNull(pkg)

    override fun contract(installed: InstalledPlayer?) = Capabilities(
        startPosition = false, reportsPosition = false, reportsCompletion = false, playlist = false, subtitles = false, title = false,
        transports = both(), preferredTransport = TransportKind.HTTP, verified = false,
    )

    override fun buildIntent(req: LaunchRequest, installed: InstalledPlayer?): Intent =
        baseIntent(req, req.mime, installed?.packageName ?: pkg)

    override fun parseResult(resultCode: Int, data: Intent?): PlayerOutcome = PlayerOutcome.NoResult
}

object PlayerAdapters {
    val known: List<PlayerAdapter> = listOf(VlcAdapter(), MxAdapter(PlayerId.MX_FREE), MxAdapter(PlayerId.MX_PRO), MpvAdapter(), JustPlayerAdapter())

    fun forId(id: PlayerId, pkg: String? = null): PlayerAdapter? = when (id) {
        PlayerId.GENERIC -> GenericAdapter(pkg)
        PlayerId.BUILT_IN -> null
        else -> known.firstOrNull { it.id == id }
    }
}
