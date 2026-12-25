package dev.offlineengine.core

import java.util.PriorityQueue
import kotlin.random.Random

/**
 * Deterministic network simulator for [Room] tests (Stage 2 plan, step 2.6).
 *
 * - Star links created by discovery: a searching node connects to the current host of its
 *   roomTag (≈ BLE scan + connect).
 * - Every datagram is independently lost with [lossPct] and delayed by
 *   [baseLatencyMs] + uniform(0, [jitterMs]). Jitter reorders packets.
 * - [kill] makes a node silent: its peers are NOT told and must detect it by timeout.
 * - [separate] puts nodes out of range of each other: their links go silent the same way.
 * - Time advances in [stepMs] steps; every live room is ticked each step.
 */
class SimNetwork(
    seed: Int,
    var lossPct: Double = 0.0,
    var baseLatencyMs: Long = 20,
    var jitterMs: Long = 0,
    private val stepMs: Long = 10,
    private val connectDelayMs: Long = 300,
) {
    private val rnd = Random(seed)
    var now = 0L
        private set

    inner class Node(val name: String) : RoomTransport {
        lateinit var room: Room
        var alive = true
        var hostingTag: Long? = null
        var searchingTag: Long? = null
        var searchSinceMs = 0L
        val data = mutableListOf<Triple<Int, Int, String>>() // sender, appChannel, text
        val events = mutableListOf<String>()
        val states = mutableListOf<RoomState>()
        var hostChanges = 0
        var area = 0
        var visible = true // false: can't be found, like an iPhone with the screen locked

        val listener = object : RoomListener {
            override fun onState(state: RoomState) { states += state }
            override fun onData(sender: Int, appChannel: Int, bytes: ByteArray, reliable: Boolean) {
                data += Triple(sender, appChannel, String(bytes))
            }
            override fun onHostChanged(hostId: Int) { hostChanges++ }
            override fun onDiagnostic(event: String, detail: String) { events += "$now $event $detail" }
        }

        override fun send(linkId: String, bytes: ByteArray) {
            if (!alive) return
            val link = links[linkId] ?: return
            val peer = link.other(this)
            if (peer.area != area) return
            if (rnd.nextDouble() * 100 < lossPct) return
            val at = now + baseLatencyMs + if (jitterMs > 0) rnd.nextLong(jitterMs + 1) else 0
            val copy = bytes.copyOf()
            schedule(at) {
                if (peer.alive) peer.room.onBytes(linkId, copy, now) // the room ignores a link it closed
            }
        }

        override fun closeLink(linkId: String) {
            val link = links.remove(linkId) ?: return
            val peer = link.other(this)
            // The peer notices the disconnect a moment later (like a BLE disconnect event).
            schedule(now + baseLatencyMs) { if (peer.alive && peer.area == area) peer.room.onLinkDown(linkId, now) }
        }

        override fun startHosting(roomTag: Long) { hostingTag = roomTag }
        override fun stopHosting() { hostingTag = null }
        override fun findHost(roomTag: Long) {
            if (searchingTag == null) searchSinceMs = now
            searchingTag = roomTag
        }
        override fun stopSearching() { searchingTag = null }

        fun texts(): List<String> = data.map { it.third }
    }

    private inner class SimLink(val id: String, val a: Node, val b: Node) {
        fun other(n: Node) = if (n === a) b else a
    }

    private val nodes = mutableListOf<Node>()
    private val links = HashMap<String, SimLink>()
    // (time, insertion order, action): equal times run in send order, so only jitter reorders.
    private val events = PriorityQueue<Triple<Long, Long, () -> Unit>>(compareBy<Triple<Long, Long, () -> Unit>> { it.first }.thenBy { it.second })
    private var nextLinkId = 1
    private var order = 0L

    private fun schedule(at: Long, action: () -> Unit) {
        events += Triple(at, order++, action)
    }

    fun node(name: String, platform: Platform = Platform.ANDROID, config: RoomConfig = RoomConfig()): Node {
        val n = Node(name)
        n.room = Room(ROOM_ID, ROOM_KEY, JvmCrypto, name, platform, n, n.listener, config)
        nodes += n
        return n
    }

    fun kill(n: Node) {
        n.alive = false
        n.hostingTag = null
        n.searchingTag = null
        links.values.filter { it.a === n || it.b === n }.map { it.id }.forEach { links.remove(it) }
    }

    /** Each group is out of range of the others. One group with everybody brings them back together. */
    fun separate(vararg groups: List<Node>) = groups.forEachIndexed { i, g -> g.forEach { it.area = i } }

    fun run(ms: Long) = runUntil(now + ms) { false }

    /** Advances time until [done] or [deadline]; returns true if [done] became true. */
    fun runUntil(deadline: Long, done: () -> Boolean): Boolean {
        while (now < deadline) {
            if (done()) return true
            now += stepMs
            while (events.isNotEmpty() && events.peek().first <= now) events.poll().third()
            discover()
            for (n in nodes) if (n.alive) n.room.tick(now)
        }
        return done()
    }

    private fun discover() {
        for (n in nodes) {
            val tag = n.searchingTag ?: continue
            if (!n.alive || now - n.searchSinceMs < connectDelayMs) continue
            val host = nodes.filter { it !== n && it.alive && it.visible && it.area == n.area && it.hostingTag == tag }
                .let { if (it.size > 1) it.random(rnd) else it.firstOrNull() } ?: continue
            val id = "L${nextLinkId++}"
            links[id] = SimLink(id, n, host)
            n.searchingTag = null
            host.room.onLinkUp(id, now, toHost = false)
            n.room.onLinkUp(id, now, toHost = true)
        }
    }

    companion object {
        val ROOM_ID = ByteArray(16) { it.toByte() }
        val ROOM_KEY = ByteArray(32) { (0x20 + it).toByte() }
    }
}
