package dev.channelcinema.core.streaming

/** Sorted set of disjoint half-open byte ranges [start, end). */
class AvailableRanges {
    private val starts = ArrayList<Long>()
    private val ends = ArrayList<Long>()

    fun add(start: Long, end: Long) {
        if (end <= start) return
        var s = start
        var e = end
        var i = 0
        while (i < starts.size && ends[i] < s) i++
        while (i < starts.size && starts[i] <= e) {
            s = minOf(s, starts[i])
            e = maxOf(e, ends[i])
            starts.removeAt(i)
            ends.removeAt(i)
        }
        starts.add(i, s)
        ends.add(i, e)
    }

    /** End of the contiguous range that contains [pos], or [pos] itself if it is not covered. */
    fun coveredEnd(pos: Long): Long {
        for (i in starts.indices) {
            if (pos < starts[i]) break
            if (pos < ends[i]) return ends[i]
        }
        return pos
    }

    fun clear() {
        starts.clear()
        ends.clear()
    }

    fun totalBytes(): Long {
        var t = 0L
        for (i in starts.indices) t += ends[i] - starts[i]
        return t
    }
}
