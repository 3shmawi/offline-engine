package dev.offlineengine.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Room behaviour over the simulated network: the Stage 2 plan's gate G3 criteria that can
 * be shown without radios (8 members, loss, jitter, host failure).
 */
class RoomSimulationTest {
    private fun SimNetwork.room8(iPhones: Int = 3, config: RoomConfig = RoomConfig()): List<SimNetwork.Node> {
        val host = node("H", Platform.ANDROID, config)
        host.room.create(now)
        val members = (1..7).map { i -> node("M$i", if (i <= iPhones) Platform.IOS else Platform.ANDROID, config) }
        members.forEach { it.room.join(now) }
        return listOf(host) + members
    }

    private fun allConnected(nodes: List<SimNetwork.Node>, size: Int = nodes.size) = nodes.all {
        (it.room.state == RoomState.CONNECTED || it.room.state == RoomState.HOSTING) && it.room.roster.members.size == size
    }

    @Test
    fun eightMembersJoinAndAgreeOnTheRoster() {
        val net = SimNetwork(seed = 1)
        val nodes = net.room8()
        assertTrue(net.runUntil(5_000) { allConnected(nodes) }, "all 8 connected with a full roster within 5 s")
        val ids = nodes.map { it.room.memberId }
        assertEquals((1..8).toList(), ids.sorted(), "unique memberIds 1..8")
        val successors = nodes[0].room.roster.successors
        assertEquals(7, successors.size)
        val androids = nodes.filter { it.room.memberId in successors.take(4) }
        assertTrue(androids.all { it.name.drop(1).toInt() > 3 }, "Android members come first in the successor list")
    }

    @Test
    fun joinCompletesAt20PercentLoss() {
        val net = SimNetwork(seed = 2, lossPct = 20.0, jitterMs = 50)
        val nodes = net.room8()
        assertTrue(net.runUntil(30_000) { allConnected(nodes) }, "everyone joined within 30 s at 20 % loss: ${nodes.map { it.room.state }}")
    }

    @Test
    fun reliableBroadcastDeliversEverythingInOrderAt10PercentLossAnd100msJitter() {
        val net = SimNetwork(seed = 3, lossPct = 10.0, jitterMs = 100)
        val nodes = net.room8()
        assertTrue(net.runUntil(20_000) { allConnected(nodes) })
        nodes.forEach { it.data.clear() }
        val perSender = 50
        // Every member (and the host) sends 50 reliable messages, 10 per second.
        repeat(perSender) { i ->
            nodes.forEach { n -> n.room.send(appChannel = 16, bytes = "${n.name}#$i".encodeToByteArray(), reliable = true, nowMs = net.now) }
            net.run(100)
        }
        val expectedCount = (nodes.size - 1) * perSender
        val done = net.runUntil(net.now + 30_000) { nodes.all { it.data.size >= expectedCount } }
        assertTrue(done, "all delivered: ${nodes.map { "${it.name}=${it.data.size}" }}")
        for (n in nodes) {
            assertEquals(expectedCount, n.data.size, "${n.name}: exactly once")
            for (other in nodes - n) {
                val got = n.texts().filter { it.startsWith("${other.name}#") }
                assertEquals((0 until perSender).map { "${other.name}#$it" }, got, "${n.name} got ${other.name}'s messages in order")
            }
        }
    }

    @Test
    fun unreliableDataIsBestEffortAndNeverDuplicated() {
        val net = SimNetwork(seed = 4, lossPct = 10.0, jitterMs = 30)
        val nodes = net.room8()
        assertTrue(net.runUntil(20_000) { allConnected(nodes) })
        nodes.forEach { it.data.clear() }
        val member = nodes[3]
        repeat(200) { i ->
            member.room.send(2, "u$i".encodeToByteArray(), reliable = false, nowMs = net.now)
            net.run(20)
        }
        net.run(1_000)
        for (n in nodes - member) {
            val got = n.texts()
            assertEquals(got.size, got.toSet().size, "no duplicates at ${n.name}")
            // two hops at 10 % loss each: expect about 81 % delivered
            assertTrue(got.size in 140..190, "${n.name} got ${got.size}/200")
        }
    }

    @Test
    fun hostFailureFirstSuccessorTakesOverAndMembersKeepTheirIds() {
        val net = SimNetwork(seed = 5, lossPct = 2.0, jitterMs = 20)
        val nodes = net.room8()
        assertTrue(net.runUntil(10_000) { allConnected(nodes) })
        val idsBefore = nodes.associate { it.name to it.room.memberId }
        val host = nodes[0]
        val successorId = host.room.roster.successors.first()
        val successor = nodes.first { it.room.memberId == successorId }
        val killedAt = net.now
        net.kill(host)
        val rest = nodes - host
        val recovered = net.runUntil(net.now + 20_000) {
            rest.all { it.room.hostId == successorId } && allConnected(rest, size = 7)
        }
        assertTrue(recovered, "recovered: ${rest.map { "${it.name}:${it.room.state}/${it.room.hostId}/${it.room.roster.members.size}" }}")
        val recoveryMs = net.now - killedAt
        assertTrue(recoveryMs <= 10_000, "recovered in $recoveryMs ms")
        assertEquals(RoomState.HOSTING, successor.room.state)
        for (n in rest) assertEquals(idsBefore[n.name], n.room.memberId, "${n.name} kept its memberId")
        assertTrue(rest.all { it.hostChanges >= 1 }, "everyone saw hostChanged")

        // Traffic flows again through the new host.
        rest.forEach { it.data.clear() }
        rest[2].room.send(16, "after".encodeToByteArray(), true, net.now)
        assertTrue(net.runUntil(net.now + 5_000) { (rest - rest[2]).all { it.texts().contains("after") } })
    }

    @Test
    fun hostAndFirstSuccessorDieSecondSuccessorTakesOver() {
        val net = SimNetwork(seed = 6)
        val nodes = net.room8()
        assertTrue(net.runUntil(10_000) { allConnected(nodes) })
        val succ = nodes[0].room.roster.successors
        val first = nodes.first { it.room.memberId == succ[0] }
        val second = nodes.first { it.room.memberId == succ[1] }
        net.kill(nodes[0])
        net.kill(first)
        val rest = nodes - nodes[0] - first
        assertTrue(net.runUntil(net.now + 25_000) { rest.all { it.room.hostId == second.room.memberId } && allConnected(rest, size = 6) },
            "second successor hosts: ${rest.map { "${it.name}:${it.room.state}/${it.room.hostId}" }}")
    }

    @Test
    fun silentMemberIsRemovedFromTheRoster() {
        val net = SimNetwork(seed = 7)
        val nodes = net.room8()
        assertTrue(net.runUntil(10_000) { allConnected(nodes) })
        net.kill(nodes[5])
        val rest = nodes - nodes[5]
        assertTrue(net.runUntil(net.now + 6_000) { allConnected(rest, size = 7) }, "removed after the link timeout")
    }

    @Test
    fun gracefulLeaveUpdatesRosterQuickly() {
        val net = SimNetwork(seed = 8)
        val nodes = net.room8()
        assertTrue(net.runUntil(10_000) { allConnected(nodes) })
        nodes[4].room.leave(net.now)
        val rest = nodes - nodes[4]
        assertTrue(net.runUntil(net.now + 1_000) { allConnected(rest, size = 7) }, "roster updated within 1 s")
        assertEquals(RoomState.CLOSED, nodes[4].room.state)
    }

    @Test
    fun ninthMemberIsRejected() {
        val net = SimNetwork(seed = 9)
        val nodes = net.room8()
        assertTrue(net.runUntil(10_000) { allConnected(nodes) })
        val ninth = net.node("M8", Platform.IOS)
        ninth.room.join(net.now)
        assertTrue(net.runUntil(net.now + 5_000) { ninth.room.state == RoomState.REJECTED })
        net.run(1_000)
        assertTrue(allConnected(nodes), "the room is unaffected")
    }

    @Test
    fun strangersWithAnotherKeyNeverJoin() {
        val net = SimNetwork(seed = 10)
        val host = net.node("H")
        host.room.create(net.now)
        val stranger = net.node("X")
        // Same roomTag (so discovery connects them) but a different key: impossible in practice,
        // the worst case for the handshake.
        stranger.room = Room(SimNetwork.ROOM_ID, ByteArray(32), JvmCrypto, "X", Platform.ANDROID, stranger, stranger.listener)
        stranger.searchingTag = host.room.roomTag
        stranger.room.join(net.now)
        stranger.searchingTag = host.room.roomTag
        net.run(15_000)
        assertEquals(1, host.room.roster.members.size)
        assertTrue(stranger.room.state != RoomState.CONNECTED)
    }
}
