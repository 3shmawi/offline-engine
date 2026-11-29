package dev.offlineengine.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JoinTest {
    private val keys = RoomKeys(ByteArray(16) { it.toByte() }, ByteArray(32) { (0x20 + it).toByte() }, JvmCrypto)
    private val codec = FrameCodec(keys, JvmCrypto)
    private val hostRoster = listOf(Member(1, Platform.ANDROID, true, "Host"))

    private fun server(capacity: Int = 8) = JoinServer(codec, keys, hostId = 1, seq = SeqCounter(), capacity = capacity)
    private fun client(name: String = "Rider") = JoinClient(codec, keys, JvmCrypto, name, Platform.IOS)
    private fun rosterWith(id: Int, name: String, p: Platform) = Roster(hostRoster + Member(id, p, false, name), listOf(id))

    @Test
    fun happyPath() {
        val s = server()
        val c = client()
        val out = s.handle("link-a", c.start(0), memberCount = 1, hostMicros = 42, rosterWith = ::rosterWith)
        assertIs<JoinServer.Outcome.Accepted>(out)
        assertEquals(2, out.memberId)
        assertTrue(c.onFrame(out.reply))
        val st = c.state
        assertIs<JoinClient.State.Joined>(st)
        assertEquals(2, st.memberId)
        assertEquals(1, st.hostId)
        assertEquals(listOf("Host", "Rider"), st.roster.members.map { it.name })
    }

    @Test
    fun lostAckRetryGetsSameMemberIdAndClientAcceptsAnyItsNonces() {
        val s = server()
        val c = client()
        val first = s.handle("link-a", c.start(0), 1, 0, ::rosterWith)
        assertIs<JoinServer.Outcome.Accepted>(first) // reply lost on the air
        assertNull(c.poll(999))
        val retry = assertNotNull(c.poll(1_000))
        val second = s.handle("link-a", retry, 2, 0, ::rosterWith)
        assertIs<JoinServer.Outcome.Accepted>(second)
        assertEquals(first.memberId, second.memberId)
        assertTrue(second.isRetry)
        // even the late first reply is accepted (it echoes a nonce we sent)
        assertTrue(c.onFrame(first.reply))
    }

    @Test
    fun retryScheduleAndTimeout() {
        val c = client()
        c.start(0)
        val retries = (0L..12_000L step 100).filter { c.poll(it) != null }
        assertEquals(listOf(1_000L, 3_000L, 7_000L), retries)
        assertEquals(JoinClient.State.TimedOut, c.state)
    }

    @Test
    fun fullRoomIsRejected() {
        val s = server(capacity = 2)
        val c = client()
        val out = s.handle("link-z", c.start(0), memberCount = 2, hostMicros = 0, rosterWith = ::rosterWith)
        assertIs<JoinServer.Outcome.Rejected>(out)
        assertTrue(c.onFrame(out.reply))
        assertEquals(JoinClient.State.Rejected(Control.REJECT_FULL), c.state)
    }

    @Test
    fun wrongRoomKeyIsIgnoredBothWays() {
        val otherKeys = RoomKeys(ByteArray(16) { it.toByte() }, ByteArray(32), JvmCrypto)
        val stranger = JoinClient(FrameCodec(otherKeys, JvmCrypto), otherKeys, JvmCrypto, "Stranger", Platform.ANDROID)
        assertEquals(JoinServer.Outcome.Ignored, server().handle("link-x", stranger.start(0), 1, 0, ::rosterWith))
    }

    @Test
    fun nonJoinFramesAreIgnoredByTheServer() {
        val ping = codec.seal(Frame(0, keys.roomTag, 2, 0, Channels.CONTROL, 1, Control.encode(Control.Ping(1, 1))))
        assertEquals(JoinServer.Outcome.Ignored, server().handle("link-a", ping, 1, 0, ::rosterWith))
    }

    @Test
    fun distinctLinksGetDistinctIds() {
        val s = server()
        val a = s.handle("a", client("A").start(0), 1, 0, ::rosterWith) as JoinServer.Outcome.Accepted
        val b = s.handle("b", client("B").start(0), 2, 0, ::rosterWith) as JoinServer.Outcome.Accepted
        assertEquals(listOf(2, 3), listOf(a.memberId, b.memberId))
    }
}
