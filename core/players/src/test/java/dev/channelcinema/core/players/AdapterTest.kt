package dev.channelcinema.core.players

import android.app.Activity
import android.content.Intent
import android.net.Uri
import dev.channelcinema.core.model.PlayerId
import dev.channelcinema.core.model.TransportKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdapterTest {
    private val video = Uri.parse("content://x.stream/v1/s1/tok/Lecture%2005.mkv")
    private val sub = SubtitleRef(Uri.parse("content://x.stream/v1/s1/tok2/sub.srt"), "English", "sub.srt")
    private val next = QueuedUri(Uri.parse("content://x.stream/v1/s2/tok3/Next.mkv"), "Next", "Next.mkv", 5000)

    private fun req(start: Long? = 3000, subs: List<SubtitleRef> = emptyList(), list: List<QueuedUri> = emptyList(), transport: TransportKind = TransportKind.CONTENT) =
        LaunchRequest(video, "video/x-matroska", "Lecture 05", "Lecture 05.mkv", 1234, start, subs, list, transport)

    private fun everyAdapter(): List<PlayerAdapter> = PlayerAdapters.known + GenericAdapter("com.example.player")

    @Test
    fun noAdapterEverAddsNewTaskFlag() {
        for (a in everyAdapter()) {
            val i = a.buildIntent(req(subs = listOf(sub), list = listOf(next)), null)
            assertEquals("${a.id}", 0, i.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
            assertTrue("${a.id} grants read", i.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(Intent.ACTION_VIEW, i.action)
            assertEquals(video, i.data)
        }
    }

    @Test
    fun clipDataCarriesEveryUriSoGrantCoversThem() {
        val i = MxAdapter(PlayerId.MX_FREE).buildIntent(req(subs = listOf(sub), list = listOf(next)), null)
        val uris = (0 until i.clipData!!.itemCount).map { i.clipData!!.getItemAt(it).uri }
        assertEquals(listOf(video, sub.uri, next.uri), uris)
    }

    @Test
    fun mxAlwaysSetsExplicitClassPerEdition() {
        assertEquals("com.mxtech.videoplayer.ad.ActivityScreen", MxAdapter(PlayerId.MX_FREE).buildIntent(req(), null).component!!.className)
        assertEquals("com.mxtech.videoplayer.ActivityScreen", MxAdapter(PlayerId.MX_PRO).buildIntent(req(), null).component!!.className)
        assertEquals("com.mxtech.videoplayer.ad", MxAdapter(PlayerId.MX_FREE).buildIntent(req(), null).component!!.packageName)
    }

    @Test
    fun mxExtrasHaveDocumentedNamesAndTypes() {
        val i = MxAdapter(PlayerId.MX_FREE).buildIntent(req(subs = listOf(sub), list = listOf(next)), null)
        assertEquals(true, i.getBooleanExtra("return_result", false))
        assertEquals("Lecture 05", i.getStringExtra("title"))
        assertEquals("Lecture 05.mkv", i.getStringExtra("filename"))
        assertEquals(1234L, i.getLongExtra("size", -1))
        assertEquals(true, i.getBooleanExtra("secure_uri", false))
        assertEquals(3000, i.getIntExtra("position", -1))
        assertArrayEquals(arrayOf("English"), i.getStringArrayExtra("subs.name"))
        assertArrayEquals(arrayOf("sub.srt"), i.getStringArrayExtra("subs.filename"))
        assertEquals(1, i.getParcelableArrayExtra("subs")!!.size)
        assertEquals(1, i.getParcelableArrayExtra("subs.enable")!!.size)
        val list = i.getParcelableArrayExtra("video_list")!!
        assertEquals(listOf<Any>(video, next.uri), list.toList())
        assertArrayEquals(arrayOf("Lecture 05", "Next"), i.getStringArrayExtra("video_list.name"))
        assertArrayEquals(longArrayOf(1234, 5000), i.getLongArrayExtra("video_list.size"))
        assertEquals(true, i.getBooleanExtra("video_list_is_explicit", false))
    }

    @Test
    fun mxVideoListAlwaysContainsTheDataUriOnce() {
        val i = MxAdapter(PlayerId.MX_PRO).buildIntent(req(list = listOf(QueuedUri(video, "dup", "dup", 1), next)), null)
        assertEquals(2, i.getParcelableArrayExtra("video_list")!!.size)
    }

    @Test
    fun vlcExtras() {
        val i = VlcAdapter().buildIntent(req(subs = listOf(sub)), null)
        assertEquals("org.videolan.vlc", i.`package`)
        assertEquals("Lecture 05", i.getStringExtra("title"))
        assertEquals(3000L, i.getLongExtra("position", -1))
        assertFalse(i.hasExtra("from_start"))
        assertEquals(sub.uri.toString(), i.getStringExtra("subtitles_location"))
    }

    @Test
    fun vlcStartingFromZeroSendsFromStartAndNoPosition() {
        for (start in listOf(null, 0L)) {
            val i = VlcAdapter().buildIntent(req(start = start), null)
            assertEquals(true, i.getBooleanExtra("from_start", false))
            assertFalse(i.hasExtra("position"))
        }
    }

    @Test
    fun mpvExtrasAndHttpMimeOverride() {
        val c = MpvAdapter().buildIntent(req(subs = listOf(sub)), null)
        assertEquals("video/x-matroska", c.type)
        assertEquals(3000, c.getIntExtra("position", -1))
        assertFalse("mpv documents no title extra", c.hasExtra("title"))
        assertEquals(1, c.getParcelableArrayExtra("subs.enable")!!.size)
        assertEquals("video/any", MpvAdapter().buildIntent(req(transport = TransportKind.HTTP), null).type)
    }

    @Test
    fun noPositionExtraWhenStartIsNull() {
        for (a in listOf(MxAdapter(PlayerId.MX_FREE), MpvAdapter(), JustPlayerAdapter())) {
            assertFalse("${a.id}", a.buildIntent(req(start = null), null).hasExtra("position"))
        }
    }

    @Test
    fun genericHasNoExtrasAndTargetsPackage() {
        val i = GenericAdapter("com.example.player").buildIntent(req(), null)
        assertEquals("com.example.player", i.`package`)
        assertFalse(i.hasExtra("position"))
        assertFalse(i.hasExtra("title"))
    }

    @Test
    fun vlcResultOkCarriesPositionAndDuration() {
        val data = Intent("org.videolan.vlc.player.result").setData(video).putExtra("extra_position", 42_000L).putExtra("extra_duration", 600_000L)
        val r = VlcAdapter().parseResult(Activity.RESULT_OK, data) as PlayerOutcome.Stopped
        assertEquals(42_000L, r.positionMs)
        assertEquals(600_000L, r.durationMs)
        assertEquals(video, r.playedUri)
    }

    @Test
    fun vlcResultOkWithoutExtrasHasNoPosition() {
        val r = VlcAdapter().parseResult(Activity.RESULT_OK, Intent()) as PlayerOutcome.Stopped
        assertNull(r.positionMs)
        assertNull(r.durationMs)
    }

    @Test
    fun vlcErrorCodes() {
        val d = Intent("org.videolan.vlc.player.result").setData(video)
        assertEquals(PlayerErrorKind.CONNECTION, (VlcAdapter().parseResult(2, d) as PlayerOutcome.Failed).kind)
        assertEquals(PlayerErrorKind.PLAYBACK, (VlcAdapter().parseResult(3, d) as PlayerOutcome.Failed).kind)
        assertEquals(PlayerErrorKind.HARDWARE_ACCELERATION, (VlcAdapter().parseResult(4, d) as PlayerOutcome.Failed).kind)
        assertEquals(PlayerErrorKind.VIDEO_TRACK_LOST, (VlcAdapter().parseResult(5, d) as PlayerOutcome.Failed).kind)
        assertEquals(PlayerErrorKind.INCOMPATIBLE_CPU, (VlcAdapter().parseResult(0, d) as PlayerOutcome.Failed).kind)
        assertEquals(PlayerErrorKind.UNKNOWN, (VlcAdapter().parseResult(9, d) as PlayerOutcome.Failed).kind)
    }

    @Test
    fun vlcBareZeroIsTheUserPressingBackNotAnError() {
        assertEquals(PlayerOutcome.NoResult, VlcAdapter().parseResult(0, null))
        assertEquals(PlayerOutcome.NoResult, VlcAdapter().parseResult(0, Intent()))
    }

    @Test
    fun mxStoppedByUserHasPositionAndIsNotCompleted() {
        val d = Intent().setData(video).putExtra("position", 90_000).putExtra("duration", 600_000).putExtra("end_by", "user")
        val r = MxAdapter(PlayerId.MX_FREE).parseResult(Activity.RESULT_OK, d) as PlayerOutcome.Stopped
        assertEquals(90_000L, r.positionMs)
        assertEquals(600_000L, r.durationMs)
        assertFalse(r.completed)
    }

    @Test
    fun mxCompletedHasNoPositionAndIsCompleted() {
        val d = Intent().setData(video).putExtra("end_by", "playback_completion")
        val r = MxAdapter(PlayerId.MX_FREE).parseResult(Activity.RESULT_OK, d) as PlayerOutcome.Stopped
        assertNull(r.positionMs)
        assertNull(r.durationMs)
        assertTrue(r.completed)
    }

    @Test
    fun mxCompletedWithoutEndByStillCountsWhenPositionAbsent() {
        val r = MxAdapter(PlayerId.MX_PRO).parseResult(Activity.RESULT_OK, Intent()) as PlayerOutcome.Stopped
        assertTrue(r.completed)
    }

    @Test
    fun mxCanceledAndErrorCodes() {
        assertEquals(PlayerOutcome.CanceledBeforeStart, MxAdapter(PlayerId.MX_FREE).parseResult(Activity.RESULT_CANCELED, null))
        val f = MxAdapter(PlayerId.MX_FREE).parseResult(Activity.RESULT_FIRST_USER, null) as PlayerOutcome.Failed
        assertEquals(PlayerErrorKind.PLAYBACK, f.kind)
    }

    @Test
    fun mpvFinishedNormallyHasNoExtrasAndIsCompleted() {
        val r = MpvAdapter().parseResult(Activity.RESULT_OK, Intent().setData(video)) as PlayerOutcome.Stopped
        assertNull(r.positionMs)
        assertTrue(r.completed)
    }

    @Test
    fun mpvUserExitHasPosition() {
        val r = MpvAdapter().parseResult(Activity.RESULT_OK, Intent().putExtra("position", 5000).putExtra("duration", 60_000)) as PlayerOutcome.Stopped
        assertEquals(5000L, r.positionMs)
        assertFalse(r.completed)
    }

    @Test
    fun mpvCanceledMeansPlaybackNeverStarted() {
        assertEquals(PlayerOutcome.CanceledBeforeStart, MpvAdapter().parseResult(Activity.RESULT_CANCELED, null))
    }

    @Test
    fun genericNeverReportsAnything() {
        assertEquals(PlayerOutcome.NoResult, GenericAdapter("p").parseResult(Activity.RESULT_OK, Intent().putExtra("position", 5)))
    }

    @Test
    fun justPlayerIsMarkedUnverified() {
        assertFalse(JustPlayerAdapter().contract(null).verified)
        assertFalse(GenericAdapter("p").contract(null).verified)
        assertTrue(VlcAdapter().contract(null).verified)
    }

    @Test
    fun mxContractAdvertisesPlaylistAndCompletion() {
        val c = MxAdapter(PlayerId.MX_FREE).contract(null)
        assertTrue(c.playlist)
        assertTrue(c.reportsCompletion)
        assertFalse(VlcAdapter().contract(null).playlist)
        assertFalse(MpvAdapter().contract(null).title)
    }

    @Test
    fun observedCapabilitiesOverrideDocumentedOnes() {
        val documented = VlcAdapter().contract(null)
        val observed = ObservedCapabilities(startPosition = false, transportWorks = mapOf(TransportKind.CONTENT to false, TransportKind.HTTP to true))
        val eff = EffectiveCapabilities.resolve(documented, observed)
        assertFalse(eff.startPosition)
        assertEquals(listOf(TransportKind.HTTP), eff.transports)
        assertEquals(TransportKind.HTTP, eff.preferredTransport)
        assertTrue(eff.reportsPosition)
    }

    @Test
    fun observedWithNoTransportResultsKeepsDocumentedTransports() {
        val documented = MpvAdapter().contract(null)
        assertEquals(documented.transports, EffectiveCapabilities.resolve(documented, ObservedCapabilities(startPosition = true)).transports)
        assertEquals(documented, EffectiveCapabilities.resolve(documented, null))
    }

    @Test
    fun observedCapabilitiesJsonRoundTrips() {
        val o = ObservedCapabilities(true, false, null, true, null, false, mapOf(TransportKind.CONTENT to true, TransportKind.HTTP to false))
        val back = ObservedCapabilities.fromJson(o.flagsJson(), o.transportJson())
        assertEquals(o, back)
        assertNotNull(back.transportWorks[TransportKind.HTTP])
    }
}
