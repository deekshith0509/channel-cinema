package dev.channelcinema.core.model

sealed class AppError(val message: String) {
    data object AuthRequired : AppError("Please log in again.")
    data class AccessLost(val source: String) : AppError("You no longer have access to $source.")
    data object MessageDeleted : AppError("This post was deleted.")
    data object MediaReplaced : AppError("The video in this post was replaced; progress was reset.")
    data object Protected : AppError("This chat restricts saving. It plays in the built-in player only.")
    data class Restricted(val text: String) : AppError(text)
    data object NotDownloadable : AppError("Telegram doesn't allow downloading this file.")
    data object Offline : AppError("No connection. Waiting\u2026")
    data object Stalled : AppError("Download stalled.")
    data class FloodWait(val seconds: Int) : AppError("Telegram asked to wait $seconds s.")
    data class InsufficientSpace(val need: Long, val free: Long) : AppError("Not enough free space.")
    data object DiskFull : AppError("Storage almost full \u2014 playback paused.")
    data class PlayerNotInstalled(val player: String) : AppError("$player isn't installed.")
    data class PlayerLaunchFailed(val player: String) : AppError("Couldn't open $player.")
    data class PlayerReportedError(val player: PlayerId, val code: Int) : AppError(playerMessage(player, code))
    data class DecoderUnsupported(val codec: String) : AppError("This device can't decode $codec.")
    data object SessionExpired : AppError("The stream ended. Play again.")
    data class Unknown(val details: String) : AppError("Something went wrong.")

    companion object {
        private fun playerMessage(player: PlayerId, code: Int): String = when {
            player == PlayerId.VLC && code == 3 -> "VLC couldn't play this file"
            player == PlayerId.VLC && code == 4 -> "VLC hardware decoding failed"
            player == PlayerId.VLC && code == 2 -> "VLC couldn't connect to the stream"
            player == PlayerId.VLC && code == 5 -> "VLC lost the video track"
            player == PlayerId.VLC && code == 0 -> "VLC isn't compatible with this CPU"
            else -> "${player.label} reported error $code"
        }
    }
}

class TdException(val code: Int, override val message: String) : RuntimeException("[$code] $message") {
    val floodWaitSeconds: Int?
        get() = if (code == 429 || message.startsWith("FLOOD_WAIT_")) {
            message.removePrefix("FLOOD_WAIT_").toIntOrNull()
                ?: Regex("retry after (\\d+)").find(message)?.groupValues?.get(1)?.toIntOrNull()
        } else null
}
