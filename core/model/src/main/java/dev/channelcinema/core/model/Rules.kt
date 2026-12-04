package dev.channelcinema.core.model

import java.time.Instant
import java.time.ZoneOffset

object MediaRules {
    val VIDEO_EXTENSIONS: Set<String> = setOf(
        "mkv", "mp4", "m4v", "webm", "mov", "avi", "wmv", "flv", "ts", "m2ts", "mts", "mpg", "mpeg", "3gp", "ogv", "vob", "rmvb",
    )

    private val MIME_BY_EXT = mapOf(
        "mkv" to "video/x-matroska", "mp4" to "video/mp4", "m4v" to "video/mp4", "webm" to "video/webm",
        "mov" to "video/quicktime", "avi" to "video/x-msvideo", "ts" to "video/mp2t", "wmv" to "video/x-ms-wmv",
        "flv" to "video/x-flv", "3gp" to "video/3gpp", "mpg" to "video/mpeg", "mpeg" to "video/mpeg",
        "m2ts" to "video/mp2t", "mts" to "video/mp2t", "ogv" to "video/ogg",
    )

    private val GENERIC_MIME = setOf("", "application/octet-stream", "application/x-binary", "binary/octet-stream")

    fun extensionOf(fileName: String): String = fileName.substringAfterLast('.', "").lowercase()

    fun baseName(fileName: String): String = if (fileName.contains('.')) fileName.substringBeforeLast('.') else fileName

    fun isSpecificMime(mime: String): Boolean = mime.lowercase() !in GENERIC_MIME

    fun mimeFor(mime: String, fileName: String): String {
        val ext = extensionOf(fileName)
        if (isSpecificMime(mime) && mime.startsWith("video/")) return mime
        return MIME_BY_EXT[ext] ?: if (isSpecificMime(mime)) mime else "video/*"
    }

    fun classifyDocument(mimeType: String, fileName: String, sizeBytes: Long): Confidence? {
        if (mimeType.lowercase().startsWith("video/")) return Confidence.HIGH
        val ext = extensionOf(fileName)
        if (ext !in VIDEO_EXTENSIONS) return null
        if (ext == "ts" && sizeBytes <= 1_048_576L) return null
        return Confidence.LOW
    }

    fun subtitleMime(ext: String): String? = when (ext.lowercase()) {
        "srt" -> "application/x-subrip"
        "ass", "ssa" -> "text/x-ssa"
        "vtt" -> "text/vtt"
        else -> null
    }

    private val URL_RE = Regex("""(https?://\S+|t\.me/\S+|www\.\S+)""", RegexOption.IGNORE_CASE)
    private val HASHTAG_RE = Regex("""#[\p{L}\p{N}_]+""")

    fun buildTitle(caption: String, fileName: String, dateSec: Long): String {
        val first = caption.lineSequence()
            .map { it.replace(URL_RE, " ").replace(HASHTAG_RE, " ").replace(Regex("\\s+"), " ").trim() }
            .firstOrNull { it.isNotEmpty() }
        if (first != null) return first.take(120)
        val base = baseName(fileName).trim()
        if (base.isNotEmpty()) return base.take(120)
        val date = Instant.ofEpochSecond(dateSec).atZone(ZoneOffset.UTC).toLocalDate()
        return "Video \u00B7 $date"
    }
}

object NaturalSort : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length.compareTo(nb.length)
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ei
                j = ej
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }
}

object SeriesParser {
    private enum class Fallback { NONE, KEYWORD, AFTER }

    private data class Rule(val regex: Regex, val fallback: Fallback = Fallback.NONE, val extract: (MatchResult) -> Triple<Int?, Int?, Int?>)

    private val RULES = listOf(
        Rule(Regex("""S(\d{1,2})[ ._-]?E(\d{1,3})""", RegexOption.IGNORE_CASE)) { Triple(it.g(1), it.g(2), null) },
        Rule(Regex("""(?<![\d])(\d{1,2})x(\d{2,3})(?![\d])""", RegexOption.IGNORE_CASE)) { Triple(it.g(1), it.g(2), null) },
        Rule(Regex("""\b(?:Episode|Ep\.?)\s*(\d{1,4})""", RegexOption.IGNORE_CASE), Fallback.KEYWORD) { Triple(null, it.g(1), null) },
        Rule(Regex("""\b(?:Part|Pt\.?)\s*(\d{1,3})""", RegexOption.IGNORE_CASE), Fallback.KEYWORD) { Triple(null, null, it.g(1)) },
        Rule(Regex("""\b(?:Lecture|Lesson|Class|Day|Chapter|Module)\s*(\d{1,3})""", RegexOption.IGNORE_CASE), Fallback.KEYWORD) { Triple(null, it.g(1), null) },
        Rule(Regex("""\[(\d{1,4})]"""), Fallback.AFTER) { Triple(null, it.g(1), null) },
        Rule(Regex("""#(\d{1,4})"""), Fallback.AFTER) { Triple(null, it.g(1), null) },
        Rule(Regex("""[ ._-](\d{1,4})$""")) { m ->
            val n = m.g(1)!!
            if (n in 1900..2099 || n in setOf(480, 720, 1080, 2160)) Triple(null, null, null) else Triple(null, n, null)
        },
    )

    private val TAGS = Regex(
        """\b(2160p|1080p|720p|480p|x264|x265|hevc|h\.?264|h\.?265|aac|web-?dl|webrip|bluray|hdr|10bit)\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun MatchResult.g(i: Int): Int? = groupValues[i].toIntOrNull()

    fun parse(title: String, fileName: String = ""): SeriesInfo? = parseOne(title) ?: parseOne(MediaRules.baseName(fileName))

    private fun parseOne(text: String): SeriesInfo? {
        if (text.isBlank()) return null
        for (rule in RULES) {
            val m = rule.regex.find(text) ?: continue
            val (season, episode, part) = rule.extract(m)
            if (season == null && episode == null && part == null) continue
            var name = text.substring(0, m.range.first)
            if (normalize(name).isEmpty()) {
                name = when (rule.fallback) {
                    Fallback.NONE -> continue
                    Fallback.KEYWORD -> m.value.takeWhile { !it.isDigit() }.trim(' ', '.')
                    Fallback.AFTER -> text.substring(m.range.last + 1)
                }
            }
            val normalized = normalize(name)
            if (normalized.isEmpty()) continue
            return SeriesInfo(clean(name), normalized, season, episode, part)
        }
        return null
    }

    private fun clean(s: String): String = s.replace(Regex("""\[[^\]]*]|\([^)]*\)"""), " ")
        .replace(Regex("""[._]+"""), " ").replace(Regex("""\s+"""), " ").trim(' ', '-', ':', '|')

    fun normalize(s: String): String = s.lowercase()
        .replace(Regex("""\[[^\]]*]|\([^)]*\)"""), " ")
        .replace(TAGS, " ")
        .replace(Regex("""[._\-:|]+"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    val ORDER: Comparator<VideoItem> = compareBy<VideoItem>({ it.season ?: Int.MAX_VALUE }, { it.episode ?: Int.MAX_VALUE }, { it.part ?: Int.MAX_VALUE }, { it.date })
}

object LogRedactor {
    private val TOKEN_PATH = Regex("""/v1/([^/\s]+)/[^/\s]+/""")
    private val PHONE = Regex("""\+?\d[\d\s\-()]{8,}\d""")

    fun redact(s: String): String = s.replace(TOKEN_PATH) { "/v1/${it.groupValues[1]}/***/" }.replace(PHONE, "<phone>")
}
