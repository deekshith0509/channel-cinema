package dev.channelcinema.core.transport.content

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import dev.channelcinema.core.model.MediaRules
import dev.channelcinema.core.model.StreamException
import dev.channelcinema.core.streaming.ByteSource
import dev.channelcinema.core.streaming.Deadline
import dev.channelcinema.core.streaming.ReadMode
import java.util.concurrent.atomic.AtomicInteger

/** Serves `content://` URIs backed by [StorageManager.openProxyFileDescriptor] (§7.1). Not exported. */
class StreamProvider : ContentProvider() {
    private val threadCounter = AtomicInteger()

    override fun onCreate(): Boolean = true

    private fun resolve(uri: Uri): ContentStream {
        val parsed = StreamUris.parse(uri) ?: throw SecurityException("bad uri")
        val stream = StreamRegistryHolder.resolver?.find(parsed.sessionId) ?: throw SecurityException("unknown session")
        if (!stream.authorize(parsed.token)) throw SecurityException("bad token")
        val caller = callingPackage
        val self = context?.packageName
        val allowed = caller != null && (caller == stream.grantee || caller == self)
        if (!allowed) throw SecurityException("caller not permitted")
        return stream
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val stream = resolve(uri)
        val cols = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
            .toTypedArray()
        val cursor = MatrixCursor(cols, 1)
        cursor.addRow(cols.map { if (it == OpenableColumns.DISPLAY_NAME) stream.displayName else stream.length })
        return cursor
    }

    override fun query(uri: Uri, projection: Array<out String>?, queryArgs: android.os.Bundle?, cancellationSignal: CancellationSignal?): Cursor =
        query(uri, projection, null, null, null)

    override fun getType(uri: Uri): String? {
        val stream = StreamRegistryHolder.resolver?.find(StreamUris.parse(uri)?.sessionId ?: return null) ?: return null
        return MediaRules.mimeFor(stream.mimeType, stream.displayName)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read-only provider")
        val stream = resolve(uri)
        val ctx = context ?: throw SecurityException("no context")
        val storage = ctx.getSystemService(StorageManager::class.java)
        val thread = HandlerThread("pfd-${stream.sessionId}-${threadCounter.incrementAndGet()}").also { it.start() }
        val source = stream.openReader()
        stream.onDescriptorOpened()
        stream.log("fd_open", "caller=$callingPackage")
        val callback = ProxyCallback(source, stream) { thread.quitSafely() }
        return try {
            storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(thread.looper))
        } catch (e: Exception) {
            callback.onRelease()
            throw e
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()

    private class ProxyCallback(
        private val source: ByteSource,
        private val stream: ContentStream,
        private val onDone: () -> Unit,
    ) : ProxyFileDescriptorCallback() {
        private var released = false

        override fun onGetSize(): Long = source.length

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            if (offset >= source.length) return 0
            val n = minOf(size.toLong(), source.length - offset).toInt()
            return try {
                val got = source.read(offset, data, 0, n, ReadMode.FULL, Deadline.NONE)
                if (got < 0) 0 else got
            } catch (e: StreamException) {
                stream.log("fd_read_error", e.kind.name)
                throw ErrnoException("onRead", OsConstants.EIO)
            }
        }

        override fun onRelease() {
            if (released) return
            released = true
            runCatching { source.close() }
            stream.log("fd_release", "")
            stream.onDescriptorReleased()
            onDone()
        }
    }
}
