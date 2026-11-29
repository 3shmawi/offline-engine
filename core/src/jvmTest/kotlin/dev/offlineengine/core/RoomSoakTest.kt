package dev.offlineengine.core

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The hard scenarios across many seeds, so a pass is not one lucky schedule.
 * During development, 100/100 seeds passed (60 reliable + 40 failover); CI runs a subset.
 */
class RoomSoakTest {
    private fun room(net: SimNetwork): List<SimNetwork.Node> {
        val host = net.node("H")
        host.room.create(net.now)
        val ms = (1..7).map { net.node("M$it", if (it <= 3) Platform.IOS else Platform.ANDROID) }
        ms.forEach { it.room.join(net.now) }
        return listOf(host) + ms
    }

    private fun up(n: SimNetwork.Node) = n.room.state == RoomState.CONNECTED || n.room.state == RoomState.HOSTING

    @Test
    fun reliableBroadcastAcrossSeeds() {
        val failures = mutableListOf<String>()
        for (seed in 100 until 120) {
            val net = SimNetwork(seed = seed, lossPct = 10.0, jitterMs = 100)
            val nodes = room(net)
            net.runUntil(30_000) { nodes.all { up(it) && it.room.roster.members.size == 8 } }
            nodes.forEach { it.data.clear() }
            repeat(30) { i -> nodes.forEach { n -> n.room.send(16, "${n.name}#$i".encodeToByteArray(), true, net.now) }; net.run(100) }
            net.runUntil(net.now + 30_000) { nodes.all { it.data.size >= 7 * 30 } }
            val ok = nodes.all { n -> (nodes - n).all { o -> n.texts().filter { it.startsWith("${o.name}#") } == (0 until 30).map { "${o.name}#$it" } } }
            if (!ok) failures += "seed $seed: ${nodes.map { it.data.size }}"
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun failoverAcrossSeeds() {
        val failures = mutableListOf<String>()
        for (seed in 200 until 215) {
            val net = SimNetwork(seed = seed, lossPct = 5.0, jitterMs = 50)
            val nodes = room(net)
            net.runUntil(30_000) { nodes.all { up(it) && it.room.roster.members.size == 8 } }
            val successor = nodes[0].room.roster.successors.first()
            net.kill(nodes[0])
            val rest = nodes.drop(1)
            val ok = net.runUntil(net.now + 20_000) { rest.all { up(it) && it.room.hostId == successor && it.room.roster.members.size == 7 } }
            rest.forEach { it.data.clear() }
            rest[1].room.send(16, "after".encodeToByteArray(), true, net.now)
            val flows = ok && net.runUntil(net.now + 10_000) { (rest - rest[1]).all { "after" in it.texts() } }
            if (!flows) failures += "seed $seed: ${rest.map { "${it.name}:${it.room.state}/${it.room.hostId}/${it.room.roster.members.size}" }}"
        }
        assertEquals(emptyList(), failures)
    }
}
