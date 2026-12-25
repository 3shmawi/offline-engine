package dev.offlineengine.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Riders who lose each other come back into one room by themselves (wire protocol §6.3). */
class RoomReunionTest {
    private fun SimNetwork.group(size: Int, iPhones: Int = 0): List<SimNetwork.Node> {
        val nodes = List(size) { node("P$it", if (it in 1..iPhones) Platform.IOS else Platform.ANDROID) }
        nodes[0].room.create(now)
        nodes.drop(1).forEach { it.room.join(now) }
        assertTrue(runUntil(now + 30_000) { together(nodes) }, "the group starts together")
        return nodes
    }

    private fun working(n: SimNetwork.Node) = n.room.state == RoomState.CONNECTED || n.room.state == RoomState.HOSTING

    private fun together(nodes: List<SimNetwork.Node>) = nodes.all { working(it) && it.room.roster.members.size == nodes.size } &&
        nodes.count { it.room.state == RoomState.HOSTING } == 1 && nodes.map { it.room.hostId }.toSet().size == 1

    private fun List<SimNetwork.Node>.describe() = map { "${it.name}:${it.room.state}/host ${it.room.hostId}/${it.room.roster.members.size}" }

    /** Splits the group, brings it back and checks that everybody has one room, the same id, and working messages. */
    private fun splitAndReturn(net: SimNetwork, nodes: List<SimNetwork.Node>, awayMs: Long, vararg parts: List<SimNetwork.Node>, talk: Boolean = false): String? {
        val ids = nodes.map { it.room.memberId }
        net.separate(*parts)
        val back = net.now + awayMs
        while (net.now < back) {
            if (talk) nodes.filter(::working).forEach { it.room.send(16, "${it.name} ${net.now}".encodeToByteArray(), true, net.now) }
            net.run(500)
        }
        net.separate(nodes)
        val since = net.now
        var ok = -1L // since when; a timeout can still be on its way after a short dropout
        val settled = net.runUntil(since + 45_000) {
            ok = if (!together(nodes)) -1 else if (ok < 0) net.now else ok
            ok >= 0 && net.now - ok >= 3_000
        }
        if (!settled) return "not together after ${awayMs / 1000} s apart: ${nodes.describe()}"
        reunionMs += ok - since
        if (nodes.map { it.room.memberId } != ids) return "ids changed: $ids -> ${nodes.map { it.room.memberId }}"
        nodes.firstOrNull { it.texts().toSet().size < it.data.size }?.let { return "${it.name} got a message twice" }
        nodes.forEach { it.data.clear() }
        repeat(20) { i -> nodes.forEach { it.room.send(16, "${it.name}#$i".encodeToByteArray(), true, net.now) }; net.run(50) }
        val want = { n: SimNetwork.Node -> (nodes - n).all { o -> n.texts().filter { it.startsWith("${o.name}#") } == List(20) { "${o.name}#$it" } } }
        if (!net.runUntil(net.now + 8_000) { nodes.all(want) }) return "messages missing after the reunion: ${nodes.map { n -> nodes.map { o -> n.texts().count { it.startsWith("${o.name}#") } } }}"
        net.run(20_000)
        return if (together(nodes)) null else "fell apart again: ${nodes.describe()}"
    }

    private val reunionMs = mutableListOf<Long>()

    @Test
    fun oneRiderDropsOutAndReturns() {
        val failures = mutableListOf<String>()
        for (size in listOf(2, 3, 4, 8)) for (away in listOf(1_000L, 3_000, 5_000, 10_000, 30_000, 120_000)) for (who in setOf(0, 1, size - 1)) {
            val net = SimNetwork(seed = size * 1000 + who, lossPct = 2.0, jitterMs = 20)
            val nodes = net.group(size, iPhones = size / 2)
            splitAndReturn(net, nodes, away, nodes - nodes[who], listOf(nodes[who]))?.let { failures += "$size phones, P$who: $it" }
        }
        println("reunion after a dropout: median ${reunionMs.sorted()[reunionMs.size / 2]} ms, worst ${reunionMs.max()} ms")
        assertEquals(emptyList(), failures)
    }

    @Test
    fun aGroupSplitsWhileTalkingAndReturns() {
        val failures = mutableListOf<String>()
        for (seed in 1..8) for (away in listOf(5_000L, 20_000, 60_000)) {
            val net = SimNetwork(seed, lossPct = 5.0, jitterMs = 50)
            val nodes = net.group(8, iPhones = 3)
            val mixed = nodes.shuffled(kotlin.random.Random(seed))
            val parts = when (seed % 4) {
                0 -> arrayOf(mixed.take(4), mixed.drop(4))
                1 -> arrayOf(mixed.take(3), mixed.drop(3))
                2 -> arrayOf(mixed.take(2), mixed.slice(2..4), mixed.drop(5))
                else -> arrayOf(mixed.take(5), listOf(mixed[5]), listOf(mixed[6]), listOf(mixed[7]))
            }
            splitAndReturn(net, nodes, away, *parts, talk = true)?.let { failures += "seed $seed, ${parts.map { it.size }}: $it" }
        }
        println("reunion after a split: median ${reunionMs.sorted()[reunionMs.size / 2]} ms, worst ${reunionMs.max()} ms")
        assertEquals(emptyList(), failures)
    }

    @Test
    fun aLockedIPhoneThatCannotBeFoundFindsTheOthers() {
        for (host in listOf(true, false)) {
            val net = SimNetwork(seed = 3)
            val nodes = net.group(2, iPhones = 1)
            val hidden = nodes[if (host) 0 else 1]
            hidden.visible = false
            assertEquals(null, splitAndReturn(net, nodes, 20_000, listOf(nodes[0]), listOf(nodes[1])))
            assertEquals(RoomState.CONNECTED, hidden.room.state)
        }
    }

    @Test
    fun theAppSeesReconnectingAndKeepsTheListUntilSomebodyIsBack() {
        val net = SimNetwork(seed = 4)
        val nodes = net.group(3)
        val away = nodes[1] // the first successor: hosts alone after the timeout
        away.states.clear()
        net.separate(listOf(nodes[0], nodes[2]), listOf(away))
        net.run(20_000)
        assertEquals(listOf(RoomState.RECONNECTING), away.states)
        assertEquals(0, away.hostChanges)
        net.separate(nodes)
        assertTrue(net.runUntil(net.now + 10_000) { together(nodes) })
        assertEquals(listOf(RoomState.RECONNECTING, RoomState.CONNECTED), away.states)
        assertEquals(0, away.hostChanges, "the host is the same as before")
        assertEquals(0, nodes[2].hostChanges, "the others did not notice")
    }

    @Test
    fun aMessageSentAtTheMomentOfTheDropoutArrivesAfterwards() {
        val net = SimNetwork(seed = 5)
        val nodes = net.group(2)
        net.separate(listOf(nodes[0]), listOf(nodes[1]))
        nodes[1].room.send(16, "stop!".encodeToByteArray(), true, net.now)
        net.run(30_000)
        net.separate(nodes)
        assertTrue(net.runUntil(net.now + 10_000) { together(nodes) })
        net.run(2_000)
        assertEquals(listOf("stop!"), nodes[0].texts())
    }

    @Test
    fun newcomersInBothPartsNeverGetTheSameId() {
        val net = SimNetwork(seed = 6)
        val nodes = net.group(4)
        net.separate(nodes.take(2), nodes.drop(2))
        net.run(10_000)
        val a = net.node("A")
        val b = net.node("B")
        b.area = 1
        a.room.join(net.now)
        b.room.join(net.now)
        assertTrue(net.runUntil(net.now + 10_000) { working(a) && working(b) })
        assertTrue(a.room.memberId != b.room.memberId, "${a.room.memberId}")
    }

    @Test
    fun nobodySearchesInACompleteRoomOrAfterSomebodyLeft() {
        val net = SimNetwork(seed = 7)
        val nodes = net.group(3)
        assertFalse(nodes.any { it.searchingTag != null })
        nodes[2].room.leave(net.now)
        net.run(1_000)
        nodes[0].room.leave(net.now)
        net.run(10_000)
        assertEquals(RoomState.HOSTING, nodes[1].room.state, "alone, and not waiting for anybody")
        assertEquals(null, nodes[1].searchingTag)
    }

    @Test
    fun theLargerPartKeepsItsRadioForTheVoice() {
        val net = SimNetwork(seed = 8)
        val nodes = net.group(5)
        net.separate(nodes.take(3), nodes.drop(3))
        net.run(20_000)
        assertEquals(null, nodes[0].searchingTag)
        assertEquals(1, nodes.drop(3).count { it.searchingTag != null })
    }

    @Test
    fun aPartThatDoesNotFitStaysTogetherAndTriesAgain() {
        val net = SimNetwork(seed = 9)
        val nodes = net.group(8)
        val (one, two) = nodes.take(4) to nodes.drop(4)
        net.separate(one, two)
        net.run(20_000)
        val newcomer = net.node("N")
        newcomer.room.join(net.now)
        assertTrue(net.runUntil(net.now + 10_000) { newcomer.room.state == RoomState.CONNECTED })
        net.separate(nodes + newcomer)
        net.run(30_000)
        assertTrue(together(one + newcomer) && together(two), (nodes + newcomer).describe().toString())
        newcomer.room.leave(net.now)
        assertTrue(net.runUntil(net.now + 20_000) { together(nodes) }, nodes.describe().toString())
    }

    /** Riders spread out and come back several times, at random, with bad radio. Development ran 2,000 seeds; CI runs 40. */
    @Test
    fun randomRides() {
        val failures = mutableListOf<String>()
        val seeds = (System.getenv("RIDES") ?: "1..40").split("..").map { it.toInt() }
        for (seed in seeds[0]..seeds[1]) {
            val rnd = kotlin.random.Random(seed)
            val net = SimNetwork(seed, lossPct = rnd.nextDouble(10.0), jitterMs = rnd.nextLong(80))
            val nodes = net.group(rnd.nextInt(2, 9), iPhones = rnd.nextInt(8))
            val androids = nodes.filter { it.room.roster.members.first { m -> m.memberId == it.room.memberId }.platform == Platform.ANDROID }
            if (androids.size > nodes.size / 2) (nodes - androids).forEach { it.visible = false }
            var error: String? = null
            for (round in 1..rnd.nextInt(1, 4)) {
                val areas = List(rnd.nextInt(2, 4)) { mutableListOf<SimNetwork.Node>() }
                nodes.forEach { areas.random(rnd).add(it) }
                error = error ?: splitAndReturn(net, nodes, rnd.nextLong(1_000, 60_000), *areas.toTypedArray(), talk = rnd.nextBoolean())
            }
            error?.let { failures += "seed $seed: $it" }
        }
        val sorted = reunionMs.sorted()
        println("reunion after random rides: ${sorted.size} times, median ${sorted[sorted.size / 2]} ms, 95 % ${sorted[sorted.size * 95 / 100]} ms, worst ${sorted.last()} ms")
        assertEquals(emptyList(), failures)
    }
}
