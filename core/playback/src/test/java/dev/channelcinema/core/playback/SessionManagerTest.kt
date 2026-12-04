package dev.channelcinema.core.playback

import dev.channelcinema.core.model.EndReason
import dev.channelcinema.core.model.ItemKey
import dev.channelcinema.core.model.SessionState
import dev.channelcinema.core.model.StreamErrorKind
import dev.channelcinema.core.model.StreamException
import dev.channelcinema.core.model.TransportKind
import dev.channelcinema.core.streaming.Deadline
import dev.channelcinema.core.streaming.ReadMode
import dev.channelcinema.core.streaming.StreamingConfig
import dev.channelcinema.core.streaming.TdFileStreamer
import dev.channelcinema.testing.FakeUpstream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.currentTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SessionManagerTest {
    private val mb = 1L shl 20
    private val grants = mutableListOf<String>()
    private val revokes = mutableListOf<String>()
    private val log = mutableListOf<String>()
    private val upstreams = mutableListOf<FakeUpstream>()
    private val ended = mutableListOf<Pair<String, EndReason>>()
    private val closedHttp = mutableListOf<String>()
    private val cfg = StreamingConfig(fdReleaseGraceMs = 15_000, resultEndGraceMs = 5_000, issueExpiryMs = 120_000, httpIdleExpiryMs = 600_000, tickMs = 50, readAheadMin = mb, readAheadUnknown = 2 * mb, chunk = mb)

    @After
    fun tearDown() = upstreams.forEach { it.shutdown() }

    private fun TestScope.manager(): SessionManager {
        val m = SessionManager(
            scope = this,
            config = cfg,
            grants = object : GrantController {
                override fun grant(packageName: String, uriString: String) { grants += "$packageName|$uriString" }
                override fun revoke(packageName: String, uriString: String) { revokes += "$packageName|$uriString" }
            },
            logger = { id, ev, d -> log += "$id:$ev:$d" },
            clock = { currentTime },
            http = object : HttpControl { override fun closeSession(sessionId: String) { closedHttp += sessionId } },
        ) { s ->
            val up = FakeUpstream(s.spec.length, bytesPerSecond = 100_000_000).also { upstreams += it }
            TdFileStreamer(up, s.spec.length, s.spec.mimeType, s.spec.displayName, cfg).retain()
        }
        m.endListener = SessionEndListener { s, r -> ended += s.id to r }
        return m
    }

    private fun spec(group: String = "g1", transport: TransportKind = TransportKind.CONTENT, grantee: String? = "org.videolan.vlc", primary: Boolean = true) =
        SessionSpec(1, ItemKey(1, 2, 3), 10, "mk", 8 * mb, "video/x-matroska", "c.mkv", "C", 0, transport, grantee, "VLC", group, primary)

    private val uri: (String, String) -> List<String> = { id, tok -> listOf("content://x/v1/$id/$tok/c.mkv") }

    private fun SessionManager.issueWithUri(spec: SessionSpec) = issue(spec, uri)

    @Test
    fun issueGrantsUriToTheGranteeOnly() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issueWithUri(spec())
        assertEquals(listOf("org.videolan.vlc|content://x/v1/${s.id}/${s.token}/c.mkv"), grants)
    }

    @Test
    fun tokenIsAuthorizedInConstantTimeAndRejectedWhenWrong() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issue(spec())
        assertTrue(s.authorize(s.token))
        assertFalse(s.authorize("wrong"))
        assertFalse(s.authorize(""))
    }

    @Test
    fun neverOpenedUriExpiresAfterTwoMinutes() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issue(spec())
        advanceTimeBy(119_000); runCurrent()
        assertEquals(SessionState.ISSUED, s.state)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(SessionState.ENDED, s.state)
        assertEquals(EndReason.ISSUE_EXPIRED, s.endReason)
        assertNull(m.find(s.id))
    }

    @Test
    fun openingCancelsIssueExpiry() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issue(spec())
        s.onDescriptorOpened()
        advanceTimeBy(300_000); runCurrent()
        assertEquals(SessionState.ACTIVE, s.state)
    }

    @Test
    fun descriptorReleaseStartsGraceAndEndsSession() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issue(spec())
        s.onDescriptorOpened()
        s.onDescriptorReleased()
        assertEquals(SessionState.IDLE, s.state)
        advanceTimeBy(14_000); runCurrent()
        assertEquals(SessionState.IDLE, s.state)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(EndReason.FD_RELEASED, s.endReason)
    }

    @Test
    fun reopeningWithinGraceKeepsTheSessionAlive() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issue(spec())
        s.onDescriptorOpened()
        s.onDescriptorReleased()
        advanceTimeBy(10_000); runCurrent()
        s.onDescriptorOpened()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(SessionState.ACTIVE, s.state)
        assertNull(s.endReason)
    }

    @Test
    fun secondDescriptorKeepsSessionActiveUntilBothReleased() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issue(spec())
        s.onDescriptorOpened(); s.onDescriptorOpened()
        s.onDescriptorReleased()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(SessionState.ACTIVE, s.state)
        s.onDescriptorReleased()
        advanceTimeBy(16_000); runCurrent()
        assertEquals(EndReason.FD_RELEASED, s.endReason)
    }

    @Test
    fun httpSessionExpiresAfterIdleWindowButSurvivesWhileConnected() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issue(spec(transport = TransportKind.HTTP, grantee = null))
        s.onConnectionOpened()
        advanceTimeBy(1_200_000); runCurrent()
        assertEquals(SessionState.ACTIVE, s.state)
        s.onConnectionClosed()
        advanceTimeBy(599_000); runCurrent()
        assertNull(s.endReason)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(EndReason.HTTP_IDLE, s.endReason)
    }

    @Test
    fun httpReconnectWithinWindowKeepsSessionAlive() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issue(spec(transport = TransportKind.HTTP, grantee = null))
        s.onConnectionOpened(); s.onConnectionClosed()
        advanceTimeBy(300_000); runCurrent()
        s.onConnectionOpened()
        advanceTimeBy(900_000); runCurrent()
        assertNull(s.endReason)
    }

    @Test
    fun playerResultEndsSessionAfterFiveSecondGrace() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issue(spec())
        s.onDescriptorOpened()
        m.onPlayerResult(s.id)
        advanceTimeBy(4_000); runCurrent()
        assertNull(s.endReason)
        advanceTimeBy(2_000); runCurrent()
        assertEquals(EndReason.PLAYER_RESULT, s.endReason)
    }

    @Test
    fun newPrimaryFromAnotherGroupSupersedesTheOldOne() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val a = m.issue(spec(group = "g1"))
        val b = m.issue(spec(group = "g2"))
        assertEquals(EndReason.SUPERSEDED, a.endReason)
        assertNull(b.endReason)
        assertEquals(listOf(b.id), m.primaries().map { it.id })
    }

    @Test
    fun secondaryAndSameGroupSessionsDoNotSupersede() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val a = m.issue(spec(group = "g1"))
        val probe = m.issue(spec(group = "g1", primary = false, grantee = null))
        val same = m.issue(spec(group = "g1"))
        assertNull(a.endReason); assertNull(probe.endReason); assertNull(same.endReason)
        val other = m.issue(spec(group = "probe", primary = false, grantee = null))
        assertNull(a.endReason); assertNull(other.endReason)
    }

    @Test
    fun stopSequenceRevokesGrantsClosesSocketsAndStopsTheStreamer() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issueWithUri(spec())
        val reader = s.openReader()
        reader.read(0, ByteArray(4096), 0, 4096, ReadMode.FULL, Deadline.afterMillis(10_000))
        m.endSession(s.id, EndReason.USER_STOP)
        assertEquals(listOf("org.videolan.vlc|content://x/v1/${s.id}/${s.token}/c.mkv"), revokes)
        assertEquals(listOf(s.id), closedHttp)
        assertEquals(listOf(s.id to EndReason.USER_STOP), ended)
        assertEquals(SessionState.ENDED, s.state)
        assertFalse(s.authorize(s.token))
        assertNull(m.find(s.id))
        val bytes = upstreams.first().downloadedBytes()
        Thread.sleep(400)
        assertEquals("downloaded_size must not grow after Stop", bytes, upstreams.first().downloadedBytes())
        try {
            s.openReader()
            fail("open after stop must be rejected")
        } catch (e: StreamException) {
            assertEquals(StreamErrorKind.REVOKED, e.kind)
        }
    }

    @Test
    fun endingTwiceIsIdempotent() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issueWithUri(spec())
        m.endSession(s.id, EndReason.USER_STOP)
        m.endSession(s.id, EndReason.ERROR)
        assertEquals(1, ended.size)
        assertEquals(EndReason.USER_STOP, s.endReason)
        assertEquals(1, revokes.size)
    }

    @Test
    fun endAllForLogoutEndsEverything() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val a = m.issue(spec(group = "g1"))
        val b = m.issue(spec(group = "g1", primary = false, grantee = null))
        m.endAll(EndReason.LOGGED_OUT)
        assertEquals(EndReason.LOGGED_OUT, a.endReason)
        assertEquals(EndReason.LOGGED_OUT, b.endReason)
        assertTrue(m.active.value.isEmpty())
    }

    @Test
    fun tokensAreUniquePerSession() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val tokens = (1..50).map { m.issue(spec(group = "g$it", grantee = null)).token }
        assertEquals(50, tokens.toSet().size)
        assertTrue(tokens.all { it.length >= 22 })
    }

    @Test
    fun activeFlowReflectsPrimarySessions() = runTest(StandardTestDispatcher()) {
        val m = manager()
        val s = m.issue(spec())
        assertEquals(listOf(s.id), m.active.value.map { it.id })
        assertEquals("VLC", m.active.value.single().playerLabel)
    }
}
