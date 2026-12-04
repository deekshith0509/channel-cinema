package dev.channelcinema.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesParserTest {
    private data class Case(val title: String, val name: String?, val season: Int? = null, val episode: Int? = null, val part: Int? = null, val file: String = "")

    private val cases = listOf(
        Case("Breaking Bad S01E02", "breaking bad", 1, 2),
        Case("Breaking.Bad.S02E10.1080p.WEB-DL", "breaking bad", 2, 10),
        Case("show s1e5", "show", 1, 5),
        Case("Show S01 E03", "show", 1, 3),
        Case("Show S01.E03", "show", 1, 3),
        Case("Show S01_E03", "show", 1, 3),
        Case("S02E10", null),
        Case("Friends 1x02", "friends", 1, 2),
        Case("Friends 10x15", "friends", 10, 15),
        Case("Movie 1920x1080", null),
        Case("Naruto Episode 12", "naruto", null, 12),
        Case("Naruto Ep. 3", "naruto", null, 3),
        Case("Naruto Ep.03 [1080p]", "naruto", null, 3),
        Case("Episode 5", "episode", null, 5),
        Case("Documentary Part 3", "documentary", null, null, 3),
        Case("Documentary Pt. 2", "documentary", null, null, 2),
        Case("Part 3 of 10", "part", null, null, 3),
        Case("Lecture 5 - Intro", "lecture", null, 5),
        Case("Physics Lecture 05", "physics", null, 5),
        Case("Math Lesson 12", "math", null, 12),
        Case("Yoga Day 07", "yoga", null, 7),
        Case("Course Chapter 3", "course", null, 3),
        Case("Course Module 4", "course", null, 4),
        Case("Spanish Class 9", "spanish", null, 9),
        Case("[12] Title", "title", null, 12),
        Case("Show [12]", "show", null, 12),
        Case("Show #12", "show", null, 12),
        Case("#12 Show", "show", null, 12),
        Case("name - 07", "name", null, 7),
        Case("name_07", "name", null, 7),
        Case("name.07", "name", null, 7),
        Case("Movie 2019", null),
        Case("Movie 1080", null),
        Case("Movie 720", null),
        Case("Movie 480p", null),
        Case("Show 12", "show", null, 12),
        Case("Dune 2", "dune", null, 2),
        Case("Random video", null),
        Case("", null),
        Case("Holiday in Rome", null),
        Case("Birthday 5", "birthday", null, 5),
        Case("Classic 9", "classic", null, 9),
        Case("Show 1080p S01E01", "show", 1, 1),
        Case("Show x265 HEVC S01E02", "show", 1, 2),
        Case("Show WEB-DL S01E02", "show", 1, 2),
        Case("Show.10bit.S01E02", "show", 1, 2),
        Case("[Group] Show - 05", "show", null, 5),
        Case("Show (2019) S01E02", "show", 1, 2),
        Case("SHOW S01E02", "show", 1, 2),
        Case("ShoW s01e02", "show", 1, 2),
        Case("Show S10E100", "show", 10, 100),
        Case("Intro", "lecture", null, 5, file = "Lecture_05.mkv"),
        Case("Cool clip", "show", 1, 2, file = "Show.S01.E02.mkv".replace("S01.E02", "S01E02")),
        Case("Show Season 2 Episode 4", "show season 2", null, 4),
        Case("Show - Ep 7 - Title", "show", null, 7),
        Case("Show - Episode 100", "show", null, 100),
        Case("Show Part 1", "show", null, null, 1),
        Case("Show Part 12", "show", null, null, 12),
        Case("The Course - Lecture 1", "the course", null, 1),
        Case("The Course - Lecture 10", "the course", null, 10),
        Case("Anime [720p] Ep 05", "anime", null, 5),
        Case("Anime 2160p 12", "anime", null, 12),
        Case("Cooking Class 3", "cooking", null, 3),
        Case("Series 4x05 HDR", "series", 4, 5),
        Case("Tutorial #3 basics", "tutorial", null, 3),
        Case("Lesson 12 - Verbs", "lesson", null, 12),
    )

    @Test
    fun table() {
        val failures = mutableListOf<String>()
        for (c in cases) {
            val r = SeriesParser.parse(c.title, c.file)
            val actual = r?.let { "${it.normalizedName}|${it.season}|${it.episode}|${it.part}" }
            val expected = c.name?.let { "$it|${c.season}|${c.episode}|${c.part}" }
            if (actual != expected) failures += "'${c.title}' file='${c.file}': expected $expected but was $actual"
        }
        assertTrue("${failures.size}/${cases.size} failed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun hasAtLeastSixtyCases() = assertTrue(cases.size >= 60)

    @Test
    fun orderSortsBySeasonEpisodePartThenDate() {
        fun item(s: Int?, e: Int?, p: Int?, d: Long) = VideoItem(
            accountId = 1, chatId = 1, messageId = d, mediaKey = "k$d", kind = VideoKind.NATIVE, title = "t",
            season = s, episode = e, part = p, date = d,
        )
        val sorted = listOf(item(1, 10, null, 5), item(1, 2, null, 9), item(null, 1, null, 1), item(1, 2, null, 3)).sortedWith(SeriesParser.ORDER)
        assertEquals(listOf(3L, 9L, 5L, 1L), sorted.map { it.messageId })
    }
}

class NaturalSortTest {
    @Test
    fun twoBeforeTen() = assertEquals(listOf("1", "2", "10"), listOf("10", "2", "1").sortedWith(NaturalSort))

    @Test
    fun episodesOrderNumerically() =
        assertEquals(listOf("Ep 2", "Ep 10", "Ep 100"), listOf("Ep 100", "Ep 2", "Ep 10").sortedWith(NaturalSort))

    @Test
    fun caseInsensitive() = assertTrue(NaturalSort.compare("a1", "A2") < 0)

    @Test
    fun prefixSortsFirst() = assertTrue(NaturalSort.compare("abc", "abcd") < 0)

    @Test
    fun leadingZerosAreEqual() = assertEquals(0, NaturalSort.compare("007", "7"))

    @Test
    fun mixedTextAndNumbers() =
        assertEquals(listOf("file1.mkv", "file2.mkv", "file10.mkv"), listOf("file10.mkv", "file1.mkv", "file2.mkv").sortedWith(NaturalSort))
}

class MediaRulesTest {
    @Test
    fun videoMimeIsHighConfidence() = assertEquals(Confidence.HIGH, MediaRules.classifyDocument("video/x-matroska", "a.bin", 10))

    @Test
    fun extensionWithGenericMimeIsLow() = assertEquals(Confidence.LOW, MediaRules.classifyDocument("application/octet-stream", "Movie.MKV", 10))

    @Test
    fun nonVideoIsRejected() = assertNull(MediaRules.classifyDocument("application/pdf", "doc.pdf", 10))

    @Test
    fun smallTsWithGenericMimeIsRejected() = assertNull(MediaRules.classifyDocument("application/octet-stream", "x.ts", 500_000))

    @Test
    fun largeTsIsAccepted() = assertEquals(Confidence.LOW, MediaRules.classifyDocument("application/octet-stream", "x.ts", 5_000_000))

    @Test
    fun tsWithVideoMimeIsAcceptedWhenSmall() = assertEquals(Confidence.HIGH, MediaRules.classifyDocument("video/mp2t", "x.ts", 100))

    @Test
    fun mimeMapping() {
        assertEquals("video/x-matroska", MediaRules.mimeFor("application/octet-stream", "a.mkv"))
        assertEquals("video/mp4", MediaRules.mimeFor("", "a.m4v"))
        assertEquals("video/quicktime", MediaRules.mimeFor("", "a.mov"))
        assertEquals("video/webm", MediaRules.mimeFor("video/webm", "a.bin"))
        assertEquals("video/*", MediaRules.mimeFor("", "a.unknown"))
    }

    @Test
    fun titleFromCaptionStripsUrlsAndHashtags() {
        assertEquals("Great talk", MediaRules.buildTitle("Great talk https://t.me/x #tag\nsecond line", "f.mkv", 0))
    }

    @Test
    fun titleSkipsEmptyFirstLine() = assertEquals("Second", MediaRules.buildTitle("#only\nSecond", "f.mkv", 0))

    @Test
    fun titleCappedAt120() = assertEquals(120, MediaRules.buildTitle("x".repeat(300), "", 0).length)

    @Test
    fun titleFallsBackToFileNameWithoutExtension() = assertEquals("Lecture 05", MediaRules.buildTitle("", "Lecture 05.mkv", 0))

    @Test
    fun titleFallsBackToDate() = assertEquals("Video \u00B7 1970-01-02", MediaRules.buildTitle("", "", 86_400))

    @Test
    fun subtitleMimes() {
        assertEquals("application/x-subrip", MediaRules.subtitleMime("SRT"))
        assertEquals("text/x-ssa", MediaRules.subtitleMime("ass"))
        assertEquals("text/vtt", MediaRules.subtitleMime("vtt"))
        assertNull(MediaRules.subtitleMime("txt"))
    }
}

class LogRedactorTest {
    @Test
    fun tokenIsRedacted() =
        assertEquals("GET /v1/abc/***/name.mkv", LogRedactor.redact("GET /v1/abc/SECRETTOKEN123/name.mkv"))

    @Test
    fun phoneIsRedacted() = assertEquals("login <phone> ok", LogRedactor.redact("login +49 170 1234567 ok"))
}

class TdExceptionTest {
    @Test
    fun parsesFloodWait() = assertEquals(12, TdException(429, "Too Many Requests: retry after 12").floodWaitSeconds)

    @Test
    fun parsesFloodWaitPrefix() = assertEquals(7, TdException(420, "FLOOD_WAIT_7").floodWaitSeconds)

    @Test
    fun otherErrorsHaveNoWait() = assertNull(TdException(400, "PHONE_NUMBER_INVALID").floodWaitSeconds)
}
