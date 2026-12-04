package dev.channelcinema.core.transport.http

/** Result of evaluating a `Range` header against a representation of [length] bytes (RFC 9110 §14). */
sealed interface RangeResult {
    /** Serve the whole body with 200. [multi] is set when several ranges were requested (permitted to ignore). */
    data class Full(val multi: Boolean = false) : RangeResult

    /** Serve bytes [start]..[end] inclusive with 206. */
    data class Partial(val start: Long, val end: Long) : RangeResult

    data object Unsatisfiable : RangeResult
}

object RangeParser {
    private val DIGITS = Regex("""\d+""")

    fun parse(header: String?, length: Long, ifRange: String? = null, etag: String? = null, lastModified: String? = null): RangeResult {
        if (header == null) return RangeResult.Full()
        if (ifRange != null) {
            val v = ifRange.trim()
            if (v != etag && v != lastModified) return RangeResult.Full()
        }
        val eq = header.indexOf('=')
        if (eq < 0 || !header.substring(0, eq).trim().equals("bytes", ignoreCase = true)) return RangeResult.Full()
        val spec = header.substring(eq + 1).trim()
        if (spec.isEmpty()) return RangeResult.Full()
        if (spec.contains(',')) return RangeResult.Full(multi = true)
        val dash = spec.indexOf('-')
        if (dash < 0 || spec.indexOf('-', dash + 1) >= 0) return RangeResult.Full()
        val first = spec.substring(0, dash).trim()
        val last = spec.substring(dash + 1).trim()
        return when {
            first.isEmpty() && last.isEmpty() -> RangeResult.Full()
            first.isEmpty() -> suffix(last, length)
            else -> startBased(first, last, length)
        }
    }

    private fun num(s: String): Long? = if (DIGITS.matches(s)) s.toLongOrNull() ?: Long.MAX_VALUE else null

    private fun suffix(last: String, length: Long): RangeResult {
        val n = num(last) ?: return RangeResult.Full()
        if (n == 0L) return RangeResult.Unsatisfiable
        val start = if (n >= length) 0 else length - n
        return RangeResult.Partial(start, length - 1)
    }

    private fun startBased(first: String, last: String, length: Long): RangeResult {
        val a = num(first) ?: return RangeResult.Full()
        if (last.isEmpty()) return if (a >= length) RangeResult.Unsatisfiable else RangeResult.Partial(a, length - 1)
        val b = num(last) ?: return RangeResult.Full()
        if (a > b) return RangeResult.Full()
        if (a >= length) return RangeResult.Unsatisfiable
        return RangeResult.Partial(a, minOf(b, length - 1))
    }
}
