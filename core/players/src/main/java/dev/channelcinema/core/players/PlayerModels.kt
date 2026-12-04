package dev.channelcinema.core.players

import android.content.Intent
import android.net.Uri
import dev.channelcinema.core.model.PlayerId
import dev.channelcinema.core.model.TransportKind

data class InstalledPlayer(
    val id: PlayerId,
    val packageName: String,
    val label: String,
    val versionName: String?,
    val versionCode: Long,
)

data class Capabilities(
    val startPosition: Boolean,
    val reportsPosition: Boolean,
    val reportsCompletion: Boolean,
    val playlist: Boolean,
    val subtitles: Boolean,
    val title: Boolean,
    val transports: List<TransportKind>,
    val preferredTransport: TransportKind,
    val verified: Boolean = true,
)

data class SubtitleRef(val uri: Uri, val name: String, val fileName: String)

data class QueuedUri(val uri: Uri, val title: String, val fileName: String, val sizeBytes: Long)

data class LaunchRequest(
    val uri: Uri,
    val mime: String,
    val title: String,
    val displayName: String,
    val sizeBytes: Long,
    val startPositionMs: Long?,
    val subtitles: List<SubtitleRef> = emptyList(),
    val playlist: List<QueuedUri> = emptyList(),
    val transport: TransportKind = TransportKind.CONTENT,
)

enum class PlayerErrorKind { INCOMPATIBLE_CPU, CONNECTION, PLAYBACK, HARDWARE_ACCELERATION, VIDEO_TRACK_LOST, UNKNOWN }

sealed interface PlayerOutcome {
    /** [completed] is what the player itself reported; callers may additionally apply the completion threshold. */
    data class Stopped(val positionMs: Long?, val durationMs: Long?, val completed: Boolean, val playedUri: Uri? = null) : PlayerOutcome
    data class Failed(val kind: PlayerErrorKind, val code: Int) : PlayerOutcome
    data object CanceledBeforeStart : PlayerOutcome
    data object NoResult : PlayerOutcome
}

interface PlayerAdapter {
    val id: PlayerId
    val packages: List<String>
    fun contract(installed: InstalledPlayer?): Capabilities
    fun buildIntent(req: LaunchRequest, installed: InstalledPlayer?): Intent
    fun parseResult(resultCode: Int, data: Intent?): PlayerOutcome
}

object IntentFlags {
    /** All URIs that must be readable by the player: the main one, subtitles and queued items. */
    fun allUris(req: LaunchRequest): List<Uri> = buildList {
        add(req.uri)
        req.subtitles.forEach { add(it.uri) }
        req.playlist.forEach { if (it.uri != req.uri) add(it.uri) }
    }
}
