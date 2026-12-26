package dev.offlineengine.core

import java.util.Collections
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A room breaks into groups that each go on with their own host, and meets again (§6.3). */
class RoomSplitTest {
    private fun splitAndMeet(groups: List<Int>, lossPct: Double, apartMs: Long, hidden: Boolean = false, limitMs: Long) {
        val size = groups.sum()
        val case = "groups $groups, $lossPct % loss, apart for $apartMs ms${if (hidden) ", hidden iPhone hosts" else ""}"
        val net = SimNetwork(seed = size * 100 + groups[0], lossPct = lossPct, jitterMs = if (lossPct > 0) 50 else 0, iPhoneHostsHidden = hidden)
        val r = SplitRoom(net, size)
        // Deal the phones out in turn, so that every group mixes both platforms. The first host is in group 0.
        val left = groups.toMutableList()
        var zone = -1
        for (n in r.nodes) {
            do zone = (zone + 1) % groups.size while (left[zone] == 0)
            left[zone]--
            n.zone = zone
        }
        r.run(apartMs, traffic = true)
        r.nodes.forEach { it.zone = 0 }
        val back = net.now
        assertTrue(r.run(60_000, traffic = true) { r.together() }, "$case: one room again: ${r.describe()}")
        val tookMs = net.now - back
        assertTrue(tookMs <= limitMs, "$case: took $tookMs ms")
        assertEquals(r.ids, r.nodes.map { it.room.memberId }, "$case: same member ids")
        assertNull(r.trafficProblem(), case)
        assertNull(r.loneHost, "$case: a phone on its own was shown as a host")
    }

    private val splits = listOf(listOf(1, 1), listOf(1, 3), listOf(3, 1), listOf(2, 2), listOf(4, 4), listOf(3, 5), listOf(5, 3), listOf(3, 3, 2))
    private val apart = listOf(2_000L, 5_000L, 10_000L, 30_000L)

    // A host with members searches 5 s of every 15 s, so two groups can take a search pause longer to meet.
    @Test fun groupsMeetAgain() = splits.forEach { s -> apart.forEach { splitAndMeet(s, 0.0, it, limitMs = 15_000) } }
    @Test fun groupsMeetAgainWithLoss() = splits.forEach { s -> apart.forEach { splitAndMeet(s, 10.0, it, limitMs = 20_000) } }
    @Test fun groupsMeetAgainWhenAndroidCannotFindIPhoneHosts() =
        splits.forEach { s -> listOf(0.0, 10.0).forEach { splitAndMeet(s, it, 30_000, hidden = true, limitMs = 30_000) } }

    /** Four phones, 0 and 1 stay together, 2 and 3 end up on their own with 2 as host. */
    private fun halves(net: SimNetwork, iPhone: (Int) -> Boolean = { false }): SplitRoom {
        val r = SplitRoom(net, 4, iPhone)
        r.nodes.drop(2).forEach { it.zone = 1 }
        assertTrue(r.run(30_000) { r.together(r.nodes.take(2)) && r.together(r.nodes.drop(2)) }, r.describe())
        return r
    }

    @Test
    fun eachGroupKeepsTalkingAndGetsNothingFromTheOtherOneTwiceOrLate() {
        val r = halves(SimNetwork(seed = 11))
        val (a, b, c, d) = r.nodes
        repeat(20) { r.nodes.forEach { r.sendFrom(it) }; r.net.run(100) }
        r.net.run(1_000)
        assertEquals((1..20).toList(), r.numbersFrom(a, b))
        assertEquals((1..20).toList(), r.numbersFrom(c, d))
        r.nodes.forEach { it.zone = 0 }
        assertTrue(r.run(15_000) { r.together() }, r.describe())
        r.nodes.forEach { r.sendFrom(it) }
        r.net.run(2_000)
        assertEquals((1..21).toList(), r.numbersFrom(a, b))
        assertEquals((1..21).toList(), r.numbersFrom(c, d))
        assertEquals(listOf(21), r.numbersFrom(a, c), "what the other group missed is not sent later")
        assertEquals(listOf(21), r.numbersFrom(d, b))
    }

    @Test
    fun theGroupOfTheYieldingHostGetsWhatItSentDuringTheMove() {
        val r = halves(SimNetwork(seed = 12))
        val (_, _, yielding, itsMember) = r.nodes
        r.nodes.forEach { it.zone = 0 }
        assertTrue(r.run(15_000) { yielding.room.state == RoomState.CONNECTED })
        repeat(3) { r.sendFrom(itsMember); r.net.run(10) } // on the old link, or later on the new one
        assertTrue(r.run(5_000) { r.together() }, r.describe())
        r.sendFrom(itsMember)
        r.net.run(3_000)
        val sent = r.numbersFrom(itsMember, yielding).last()
        for (n in r.nodes - itsMember) assertEquals((1..sent).toList(), r.numbersFrom(itsMember, n), n.name)
    }

    @Test
    fun aGroupWithAnAndroidHostWinsOverALargerOneWithAnIPhoneHost() {
        val net = SimNetwork(seed = 13, iPhoneHostsHidden = true)
        val r = SplitRoom(net, 5, iPhone = { it >= 2 })
        r.nodes.drop(2).forEach { it.zone = 1 }
        assertTrue(r.run(30_000) { r.together(r.nodes.take(2)) && r.together(r.nodes.drop(2)) }, r.describe())
        r.nodes.forEach { it.zone = 0 }
        assertTrue(r.run(30_000) { r.together() }, r.describe())
        assertEquals(RoomState.HOSTING, r.nodes[0].room.state)
    }

    @Test
    fun aPhoneOnItsOwnNeverMovesAGroup() {
        val r = SplitRoom(SimNetwork(seed = 14), 4, iPhone = { it > 0 })
        r.nodes[0].away = true // the only Android phone, and the first host
        assertTrue(r.run(30_000) { r.together(r.nodes.drop(1)) }, r.describe())
        val host = r.nodes.single { it.room.state == RoomState.HOSTING }
        r.nodes[0].away = false
        assertTrue(r.run(15_000) { r.together() }, r.describe())
        assertEquals(RoomState.HOSTING, host.room.state)
    }

    @Test
    fun newMembersOfBothGroupsGetDifferentIds() {
        for (seed in 20 until 40) {
            val r = halves(SimNetwork(seed = seed, lossPct = 5.0, jitterMs = 30))
            val new = (0 until 4).map { i -> r.net.node("X$i").also { it.zone = i % 2; it.room.join(r.net.now) } }
            r.net.run(15_000)
            assertTrue(new.all { it.room.state == RoomState.CONNECTED }, "seed $seed")
            val all = r.nodes + new
            val ids = all.map { it.room.memberId }
            assertEquals(8, ids.toSet().size, "seed $seed: $ids")
            all.forEach { it.zone = 0 }
            assertTrue(r.net.runUntil(r.net.now + 40_000) { r.together(all) }, "seed $seed")
            assertEquals(ids, all.map { it.room.memberId }, "seed $seed")
        }
    }

    @Test
    fun aMemberThatAFullRoomTurnsAwayKeepsLooking() {
        val net = SimNetwork(seed = 15)
        val small = RoomConfig(capacity = 3)
        val nodes = List(6) { net.node("P$it", config = small) }
        val (a, b, c, d, e) = nodes
        val f = nodes[5]
        fun joined(vararg n: SimNetwork.Node) = net.runUntil(net.now + 40_000) { n.all { it.room.state == RoomState.CONNECTED } }
        a.room.create(net.now)
        b.room.join(net.now)
        assertTrue(joined(b))
        b.zone = 1
        assertTrue(net.runUntil(net.now + 20_000) { b.room.state == RoomState.RECONNECTING && b.hostingTag != null })
        listOf(c, d).forEach { it.room.join(net.now) }
        listOf(e, f).forEach { it.zone = 1; it.room.join(net.now) }
        assertTrue(joined(c, d, e, f))
        // Not the first successor, so it searches before it would take over. Host A is full and never saw it.
        val last = listOf(e, f).maxByOrNull { it.room.memberId }!!
        last.zone = 0
        net.run(20_000)
        assertTrue(last.events.any { " join_rejected " in it }, "met the full room: ${last.events}")
        assertEquals(RoomState.RECONNECTING, last.room.state)
        assertEquals(3, a.room.roster.members.size)
        last.zone = 1
        assertTrue(joined(last), "back with its own group: ${last.events.takeLast(6)}")
    }

    @Test
    fun groupsTooLargeForOneRoomStayApartUntilThereIsSpace() {
        val net = SimNetwork(seed = 41)
        val r = SplitRoom(net, 6, iPhone = { false })
        r.nodes.drop(3).forEach { it.zone = 1 }
        assertTrue(r.run(30_000) { r.together(r.nodes.take(3)) && r.together(r.nodes.drop(3)) }, r.describe())
        val new = (0 until 3).map { i -> net.node("X$i").also { it.zone = i % 2; it.room.join(net.now) } }
        net.run(5_000)
        val all = r.nodes + new // 3 + 2 and 3 + 1: one too many
        val states = all.map { it.states.size }
        all.forEach { it.zone = 0 }
        net.run(90_000)
        assertEquals(states, all.map { it.states.size }, "nobody is thrown out")
        assertEquals(2, all.count { it.room.state == RoomState.HOSTING })
        assertTrue(all.sumOf { n -> n.events.count { " merge_offer " in it } } <= 8, "a refused host waits before it asks again")
        new[0].room.leave(net.now)
        assertTrue(net.runUntil(net.now + 60_000) { r.together(all - new[0]) }, "one room once there is space")
    }

    /** Someone outside the group who recorded a host offer can't make a host step down with it. */
    @Test
    fun aReplayedOfferDoesNotStopAHost() {
        val recorded = mutableListOf<ByteArray>()
        val sentBack = mutableListOf<ByteArray>()
        fun transport(out: MutableList<ByteArray>) = object : RoomTransport {
            override fun send(linkId: String, bytes: ByteArray) { out += bytes }
            override fun closeLink(linkId: String) {}
            override fun startHosting(roomTag: Long) {}
            override fun stopHosting() {}
            override fun findHost(roomTag: Long) {}
            override fun stopSearching() {}
        }
        val keys = RoomKeys(SimNetwork.ROOM_ID, SimNetwork.ROOM_KEY, JvmCrypto)
        val offer = JoinClient(FrameCodec(keys, JvmCrypto), keys, JvmCrypto, "Other", Platform.ANDROID, previousMemberId = 5, hostMembers = 4)
        recorded += offer.start(0)

        val room = Room(SimNetwork.ROOM_ID, SimNetwork.ROOM_KEY, JvmCrypto, "Host", Platform.ANDROID, transport(sentBack))
        room.create(0)
        room.onLinkUp("replay", 0, outgoing = false)
        room.onBytes("replay", recorded[0], 10)
        assertEquals(1, sentBack.size, "the host would yield, so it answers with an offer of its own")
        assertNotEquals(true, offer.onFrame(sentBack[0]), "which is not a JOIN_ACK")
        for (t in 20L..20_000L step 10) {
            if (t % 1_000 == 0L) room.onBytes("replay", recorded[0], t)
            room.tick(t)
            assertEquals(RoomState.HOSTING, room.state)
        }
        assertEquals(1, room.roster.members.size)
    }

    /** Random groups, moves, loss and platforms; phones also join, leave and die while the room is split. */
    @Test
    fun randomSplitsAlwaysEndInOneRoom() {
        val problems = Collections.synchronizedList(mutableListOf<String>())
        (0 until 400).toList().parallelStream().forEach { seed ->
            runCatching { if (seed % 2 == 0) randomMoves(seed) else randomChurn(seed) }
                .onFailure { problems += "seed $seed: $it" }.getOrNull()?.let { problems += "seed $seed: $it" }
        }
        assertEquals(emptyList(), problems.sorted())
    }

    private fun randomMoves(seed: Int): String? {
        val rnd = Random(seed)
        val net = SimNetwork(seed, lossPct = listOf(0.0, 5.0, 10.0, 20.0)[rnd.nextInt(4)], jitterMs = listOf(0L, 50L, 100L)[rnd.nextInt(3)], iPhoneHostsHidden = rnd.nextBoolean())
        val r = SplitRoom(net, 2 + rnd.nextInt(7), iPhone = { it > 0 && rnd.nextBoolean() })
        repeat(1 + rnd.nextInt(3)) {
            r.nodes.forEach { it.zone = rnd.nextInt(3) }
            r.run(1_000L + rnd.nextInt(if (rnd.nextBoolean()) 5_000 else 30_000), traffic = true)
        }
        r.nodes.forEach { it.zone = 0 }
        if (!r.run(90_000, traffic = true) { r.together() }) return "not one room: ${r.describe()}"
        r.loneHost?.let { return "shown as a host on its own: $it" }
        if (r.nodes.map { it.room.memberId } != r.ids) return "ids changed: ${r.ids} to ${r.describe()}"
        return r.trafficProblem()
    }

    private fun randomChurn(seed: Int): String? {
        val rnd = Random(seed)
        val net = SimNetwork(seed, lossPct = listOf(0.0, 5.0, 10.0)[rnd.nextInt(3)], jitterMs = 50)
        val r = SplitRoom(net, 3 + rnd.nextInt(3), iPhone = { it > 0 && rnd.nextBoolean() })
        val nodes = r.nodes.toMutableList()
        repeat(2 + rnd.nextInt(3)) { round ->
            nodes.forEach { it.zone = rnd.nextInt(3) }
            net.run(1_000L + rnd.nextInt(15_000))
            when (rnd.nextInt(4)) {
                0, 1 -> if (nodes.size < 8) {
                    nodes += net.node("X$round", if (rnd.nextBoolean()) Platform.IOS else Platform.ANDROID).also { it.zone = rnd.nextInt(3); it.room.join(net.now) }
                }
                2 -> if (nodes.size > 2) net.kill(nodes.removeAt(rnd.nextInt(nodes.size)))
                3 -> if (nodes.size > 2) nodes.removeAt(rnd.nextInt(nodes.size)).room.leave(net.now)
            }
            net.run(1_000L + rnd.nextInt(15_000))
        }
        nodes.forEach { it.zone = 0 }
        if (!net.runUntil(net.now + 90_000) { r.together(nodes) }) return "not one room: ${nodes.map { "${it.name}#${it.room.memberId}:${it.room.state}" }}"
        return if (nodes.map { it.room.memberId }.toSet().size == nodes.size) null else "one id for two phones"
    }
}
