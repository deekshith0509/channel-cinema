package dev.channelcinema.core.streaming.synthetic

import dev.channelcinema.core.streaming.ByteSource
import dev.channelcinema.core.streaming.Deadline
import dev.channelcinema.core.streaming.ReadMode
import java.security.MessageDigest

/** Byte i is a deterministic hash of i, so files over 4 GB need no storage. */
class SyntheticByteSource(
    override val length: Long,
    override val mimeType: String = "video/x-matroska",
    override val displayName: String = "synthetic.mkv",
) : ByteSource {
    @Volatile
    var closed = false
        private set

    override fun read(position: Long, dst: ByteArray, off: Int, size: Int, mode: ReadMode, deadline: Deadline): Int {
        if (position >= length) return -1
        val n = minOf(size.toLong(), length - position).toInt()
        fill(position, dst, off, n)
        return n
    }

    override fun close() {
        closed = true
    }

    fun sha256(start: Long, endExclusive: Long): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        var p = start
        while (p < endExclusive) {
            val n = minOf(buf.size.toLong(), endExclusive - p).toInt()
            fill(p, buf, 0, n)
            md.update(buf, 0, n)
            p += n
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        fun byteAt(i: Long): Byte {
            var x = i * -7046029254386353131L
            x = x xor (x ushr 29)
            x *= -4658895280553007687L
            return (x ushr 56).toByte()
        }

        fun fill(position: Long, dst: ByteArray, off: Int, n: Int) {
            for (k in 0 until n) dst[off + k] = byteAt(position + k)
        }
    }
}
