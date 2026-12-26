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
 * - Nodes hear each other only inside the same [Node.zone]. Moving a node to another zone (or
 *   setting [Node.away]) takes it out of range: its packets are lost and it is not discovered,
 *   but its room keeps running and nobody is told. Moving it back ends that.
 * - Time advances in [stepMs] steps; every live room is ticked each step.
 */
class SimNetwork(
    seed: Int,
    var lossPct: Double = 0.0,
    var baseLatencyMs: Long = 20,
    var jitterMs: Long = 0,
    private val stepMs: Long = 10,
    private val connectDelayMs: Long = 300,
    /** iPhones in the background: an Android phone can't discover them as hosts (an iPhone can). */
    private val iPhoneHostsHidden: Boolean = false,
) {
    private val rnd = Random(seed)
    var now = 0L
        private set

    inner class Node(val name: String, val platform: Platform) : RoomTransport {
        lateinit var room: Room
        var alive = true
        var hostingTag: Long? = null
        var searchingTag: Long? = null
        var searchSinceMs = 0L
        /** Radio range: nodes with the same zone hear each other, others don't. */
        var zone = 0
        /** Out of range of everyone. Setting it back to false returns to zone 0. */
        var away: Boolean
            get() = zone < 0
            set(v) { zone = if (v) -1 - nodes.indexOf(this) else 0 }
        internal val seenSinceMs = HashMap<Node, Long>() // hosts heard in the current search
        val data = mutableListOf<Triple<Int, Int, String>>() // sender, appChannel, text
        val events = mutableListOf<String>()
        val states = mutableListOf<RoomState>()
        var hostChanges = 0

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
            if (rnd.nextDouble() * 100 < lossPct) return
            val at = now + baseLatencyMs + if (jitterMs > 0) rnd.nextLong(jitterMs + 1) else 0
            val copy = bytes.copyOf()
            schedule(at) {
                // Also when this side has closed the link meanwhile: what was sent before still arrives.
                if (inRange(this, peer)) peer.room.onBytes(linkId, copy, now)
            }
        }

        override fun closeLink(linkId: String) {
            val link = links.remove(linkId) ?: return
            val peer = link.other(this)
            // In range, the peer notices the disconnect a moment later (like a BLE disconnect event).
            // Out of range it hears nothing and has to time out by itself.
            if (inRange(this, peer)) schedule(now + baseLatencyMs) { if (peer.alive) peer.room.onLinkDown(linkId, now) }
        }

        override fun startHosting(roomTag: Long) { hostingTag = roomTag }
        override fun stopHosting() { hostingTag = null }
        override fun findHost(roomTag: Long) {
            if (searchingTag == null) {
                searchSinceMs = now
                seenSinceMs.clear()
            }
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
        val n = Node(name, platform)
        n.room = Room(ROOM_ID, ROOM_KEY, JvmCrypto, name, platform, n, n.listener, config)
        nodes += n
        return n
    }

    private fun inRange(a: Node, b: Node) = a.alive && b.alive && a.zone == b.zone

    fun kill(n: Node) {
        n.alive = false
        n.hostingTag = null
        n.searchingTag = null
        links.values.filter { it.a === n || it.b === n }.map { it.id }.forEach { links.remove(it) }
    }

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

    /** A searching node connects to the host it has heard for longest, [connectDelayMs] after first hearing it. */
    private fun discover() {
        for (n in nodes) {
            val tag = n.searchingTag ?: continue
            if (!n.alive) continue
            val heard = nodes.filter {
                it !== n && it.hostingTag == tag && inRange(it, n) &&
                    !(iPhoneHostsHidden && it.platform == Platform.IOS && n.platform == Platform.ANDROID)
            }
            n.seenSinceMs.keys.retainAll(heard.toSet())
            heard.forEach { n.seenSinceMs.getOrPut(it) { now } }
            val host = heard.minByOrNull { n.seenSinceMs.getValue(it) } ?: continue
            if (now - maxOf(n.searchSinceMs, n.seenSinceMs.getValue(host)) < connectDelayMs) continue
            val id = "L${nextLinkId++}"
            links[id] = SimLink(id, n, host)
            n.searchingTag = null
            host.room.onLinkUp(id, now, outgoing = false)
            n.room.onLinkUp(id, now, outgoing = true)
        }
    }

    companion object {
        val ROOM_ID = ByteArray(16) { it.toByte() }
        val ROOM_KEY = ByteArray(32) { (0x20 + it).toByte() }
    }
}
