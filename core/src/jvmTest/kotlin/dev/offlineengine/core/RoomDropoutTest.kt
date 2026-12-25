package dev.offlineengine.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One phone goes out of range and comes back (§6.2, §6.3; test T11 in docs/assessment.md, simulated). */
class RoomDropoutTest {
    /** Every phone in turn, the host (index 0) included. */
    private fun everyoneComesBack(size: Int, lossPct: Double) {
        for (awayMs in listOf(2_000L, 5_000L, 10_000L, 30_000L)) for (who in 0 until size) {
            val case = "$size phones, $lossPct % loss, ${if (who == 0) "host" else "member $who"} away for $awayMs ms"
            val r = SplitRoom(SimNetwork(seed = 1000 + who, lossPct = lossPct, jitterMs = if (lossPct > 0) 50 else 0), size)
            r.nodes[who].away = true
            r.run(awayMs, traffic = true)
            r.nodes[who].away = false
            val back = r.net.now
            assertTrue(r.run(60_000, traffic = true) { r.together() }, "$case: one room again: ${r.describe()}")
            val tookMs = r.net.now - back
            assertTrue(tookMs <= 5_000, "$case: took $tookMs ms")
            assertEquals(r.ids, r.nodes.map { it.room.memberId }, "$case: same member ids")
            assertNull(r.trafficProblem(), case)
            assertTrue(r.together(), "$case: still one room: ${r.describe()}")
            assertNull(r.loneHost, "$case: a phone on its own was shown as a host")
        }
    }

    @Test fun twoPhones() = everyoneComesBack(2, 0.0)
    @Test fun twoPhonesWithLoss() = everyoneComesBack(2, 10.0)
    @Test fun fourPhones() = everyoneComesBack(4, 0.0)
    @Test fun fourPhonesWithLoss() = everyoneComesBack(4, 10.0)
    @Test fun eightPhones() = everyoneComesBack(8, 0.0)
    @Test fun eightPhonesWithLoss() = everyoneComesBack(8, 10.0)

    @Test
    fun bothPhonesOfACutRoomSayReconnectingAndKeepTheHost() {
        val r = SplitRoom(SimNetwork(seed = 1), 2)
        val (host, member) = r.nodes
        member.away = true
        r.run(30_000)
        for (n in r.nodes) {
            assertEquals(RoomState.RECONNECTING, n.room.state, n.name)
            assertEquals(1, n.room.hostId, "${n.name}: hostId stays the last host in contact")
            assertFails("${n.name} can't send") { n.room.send(1, byteArrayOf(1), true, r.net.now) }
        }
        member.away = false
        assertTrue(r.run(5_000) { r.together() }, r.describe())
        assertEquals(RoomState.HOSTING, host.room.state, "the lower id wins between two lone Android hosts")
        assertEquals(0, host.hostChanges + member.hostChanges, "the app never saw another host")
        assertEquals(listOf(RoomState.JOINING, RoomState.CONNECTED, RoomState.RECONNECTING, RoomState.CONNECTED), member.states)
    }

    @Test
    fun aHostWhoseLastMemberLeftOnPurposeIsNotCutOff() {
        val r = SplitRoom(SimNetwork(seed = 2), 2)
        r.nodes[1].room.leave(r.net.now)
        r.net.run(20_000)
        assertEquals(RoomState.HOSTING, r.nodes[0].room.state)
        assertNull(r.nodes[0].searchingTag, "nobody to look for")
    }

    @Test
    fun aMemberWhoseHostLeftOnPurposeIsNotCutOff() {
        val r = SplitRoom(SimNetwork(seed = 3), 2)
        r.nodes[0].room.leave(r.net.now)
        r.net.run(2_000)
        assertEquals(RoomState.HOSTING, r.nodes[1].room.state)
        assertEquals(2, r.nodes[1].room.hostId)
    }

    @Test
    fun aHostWithEveryoneThereDoesNotSearch() {
        val r = SplitRoom(SimNetwork(seed = 4), 4)
        repeat(60) {
            r.net.run(500)
            assertNull(r.nodes[0].searchingTag)
        }
    }

    @Test
    fun aHostThatMissesSomeoneSearchesFiveOfEveryFifteenSeconds() {
        val r = SplitRoom(SimNetwork(seed = 5), 4)
        r.nodes[3].away = true
        r.net.run(20_000)
        val searching = (0 until 300).count { r.net.run(100); r.nodes[0].searchingTag != null }
        assertTrue(searching in 95..105, "searched ${searching * 100} ms of 30 s")
    }

    /** Both were lost before this change: the frames were sent again and then thrown away as old. */
    @Test
    fun messagesOnTheirWayWhenAMemberDropsOutArriveAfterItsReturn() {
        val r = SplitRoom(SimNetwork(seed = 6), 4)
        val (host, a, b) = r.nodes
        b.away = true
        repeat(10) { r.sendFrom(host); r.sendFrom(a); r.net.run(100) }
        r.net.run(3_000)
        b.away = false
        assertTrue(r.run(5_000) { r.together() })
        r.sendFrom(host)
        r.net.run(2_000)
        assertEquals((1..11).toList(), r.numbersFrom(host, b))
        assertEquals((1..10).toList(), r.numbersFrom(a, b))
    }

    /** Sent in the seconds before the phones notice that the contact is gone, and nobody can have it yet. */
    @Test
    fun theLastWordsBeforeADropoutArriveHoweverLongItTakes() {
        for (size in listOf(2, 4, 8)) for (who in 0 until size) for (awayMs in listOf(2_000L, 5_000L, 12_000L, 60_000L)) for (lossPct in listOf(0.0, 10.0)) {
            val case = "$size phones, node $who away for $awayMs ms, $lossPct % loss"
            val r = SplitRoom(SimNetwork(seed = 2000 + who, lossPct = lossPct, jitterMs = 20), size)
            val n = r.nodes[who]
            n.away = true
            repeat(3) { r.sendFrom(n); r.net.run(200) }
            r.net.run(awayMs - 600)
            n.away = false
            assertTrue(r.run(30_000) { r.together() }, "$case: ${r.describe()}")
            r.net.run(500)
            assertTrue(r.sendFrom(n), case)
            r.net.run(8_000)
            for (other in r.nodes - n) assertEquals((1..4).toList(), r.numbersFrom(n, other), "$case: at ${other.name}")
        }
    }

    @Test
    fun messagesOfTheNextHostSentWhileTheOldOneWasDyingArrive() {
        val r = SplitRoom(SimNetwork(seed = 7), 4, iPhone = { false })
        val next = r.nodes[1]
        r.net.kill(r.nodes[0])
        repeat(5) { assertTrue(r.sendFrom(next)); r.net.run(100) }
        val rest = r.nodes.drop(1)
        assertTrue(r.run(15_000) { r.together(rest) }, r.describe())
        assertTrue(r.sendFrom(next))
        r.net.run(2_000)
        for (n in rest - next) assertEquals((1..6).toList(), r.numbersFrom(next, n), n.name)
    }
}
