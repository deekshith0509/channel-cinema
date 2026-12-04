package dev.channelcinema.core.streaming

enum class ReadMode { AT_LEAST_ONE, FULL }

class Deadline private constructor(private val atNanos: Long) {
    fun remainingNanos(): Long = if (atNanos == Long.MAX_VALUE) Long.MAX_VALUE else atNanos - System.nanoTime()
    fun expired(): Boolean = remainingNanos() <= 0

    companion object {
        val NONE = Deadline(Long.MAX_VALUE)
        fun afterMillis(ms: Long) = Deadline(System.nanoTime() + ms * 1_000_000L)
    }
}

interface ByteSource {
    val length: Long
    val mimeType: String
    val displayName: String

    /** Returns bytes read (>=1) or -1 at EOF; throws [dev.channelcinema.core.model.StreamException]. */
    fun read(position: Long, dst: ByteArray, off: Int, size: Int, mode: ReadMode, deadline: Deadline): Int

    fun close()
}

data class StreamingConfig(
    val urgentWindow: Long = 4L shl 20,
    val probeWindow: Long = 2L shl 20,
    val chunk: Long = 16L shl 20,
    val readAheadSecondsWifi: Int = 60,
    val readAheadSecondsMetered: Int = 20,
    val readAheadMin: Long = 8L shl 20,
    val readAheadMax: Long = 128L shl 20,
    val readAheadUnknown: Long = 32L shl 20,
    val stallTimeoutMs: Long = 30_000,
    val coldStartTimeoutMs: Long = 120_000,
    val fdReleaseGraceMs: Long = 15_000,
    val resultEndGraceMs: Long = 5_000,
    val issueExpiryMs: Long = 120_000,
    val httpIdleExpiryMs: Long = 600_000,
    val cacheKeepMs: Long = 24L * 3600_000,
    val cacheMaxItems: Int = 3,
    val cacheMaxBytes: Long = 4L shl 30,
    val diskReservePause: Long = 200L shl 20,
    val diskReserveResume: Long = 400L shl 20,
    val farProbeDistance: Long = 32L shl 20,
    val tickMs: Long = 1_000,
    val prefixRequeryMs: Long = 500,
) {
    fun readAheadSeconds(metered: Boolean) = if (metered) readAheadSecondsMetered else readAheadSecondsWifi
}
