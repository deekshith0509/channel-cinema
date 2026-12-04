package dev.channelcinema.core.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import dev.channelcinema.core.model.StreamErrorKind
import dev.channelcinema.core.model.StreamException
import dev.channelcinema.core.streaming.ByteSource
import dev.channelcinema.core.streaming.Deadline
import dev.channelcinema.core.streaming.ReadMode
import java.io.IOException
import java.io.InterruptedIOException

object TgStreamUri {
    const val SCHEME = "tgstream"

    fun build(sessionId: String, token: String): Uri = Uri.Builder().scheme(SCHEME).authority(sessionId).appendPath(token).build()

    fun parse(uri: Uri): Pair<String, String>? {
        if (uri.scheme != SCHEME) return null
        val id = uri.host ?: return null
        val token = uri.pathSegments.firstOrNull() ?: return null
        return id to token
    }
}

/** Reads a session's bytes straight from the streamer for the built-in player, the metadata probe and HLS segments. */
@UnstableApi
class TdlibDataSource(private val sessions: (String) -> ManagedSession?) : BaseDataSource(/* isNetwork = */ true) {
    private var uri: Uri? = null
    private var reader: ByteSource? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    @Volatile
    private var closed = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        closed = false
        transferInitializing(dataSpec)
        val (id, token) = TgStreamUri.parse(dataSpec.uri) ?: throw IOException("not a tgstream uri: ${dataSpec.uri}")
        val session = sessions(id) ?: throw IOException("unknown or ended session")
        if (!session.authorize(token)) throw IOException("session not authorized")
        position = dataSpec.position
        if (position > session.length) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else session.length - position
        reader = try {
            session.openReader()
        } catch (e: StreamException) {
            throw IOException(e)
        }
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val r = reader ?: throw IOException("not open")
        if (closed || Thread.currentThread().isInterrupted) throw InterruptedIOException("closed")
        val n = try {
            r.read(position, buffer, offset, minOf(length.toLong(), remaining).toInt(), ReadMode.AT_LEAST_ONE, Deadline.NONE)
        } catch (e: StreamException) {
            if (e.kind == StreamErrorKind.REVOKED) throw InterruptedIOException(e.message)
            throw e
        }
        if (n < 0) return C.RESULT_END_OF_INPUT
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        closed = true
        try {
            reader?.close()
        } finally {
            reader = null
            uri = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    class Factory(private val sessions: (String) -> ManagedSession?) : DataSource.Factory {
        override fun createDataSource(): DataSource = TdlibDataSource(sessions)
    }
}
