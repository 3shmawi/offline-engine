package dev.offlineengine.core

/** Shared by the dropout and split tests: a room in a [SimNetwork] and what a healthy one looks like. */
class SplitRoom(val net: SimNetwork, size: Int, iPhone: (Int) -> Boolean = { it in 1..size * 3 / 8 }) {
    val nodes = (0 until size).map { net.node("N$it", if (iPhone(it)) Platform.IOS else Platform.ANDROID) }
    private val sent = HashMap<SimNetwork.Node, Int>()

    /** Set when a node that is alone was shown to the app as a working host. */
    var loneHost: String? = null
        private set

    init {
        nodes[0].room.create(net.now)
        nodes.drop(1).forEach { it.room.join(net.now) }
        check(net.runUntil(120_000) { together() }) { "setup: ${describe()}" }
        net.run(1_000)
    }

    val ids = nodes.map { it.room.memberId }

    /** Exactly one host, and everybody in its room with everybody else in the roster. */
    fun together(of: List<SimNetwork.Node> = nodes): Boolean {
        val host = of.singleOrNull { it.room.state == RoomState.HOSTING } ?: return false
        val all = of.map { it.room.memberId }.toSet()
        return of.count { it.hostingTag != null } == 1 && of.all { n ->
            (n === host || n.room.state == RoomState.CONNECTED) && n.room.hostId == host.room.memberId &&
                n.room.roster.members.map { it.memberId }.toSet() == all && n.room.roster.members.size == of.size
        }
    }

    /** Runs for [ms] and watches for [loneHost]. With [traffic], every node that can send a reliable message does so each 500 ms. */
    fun run(ms: Long, traffic: Boolean = false, until: () -> Boolean = { false }): Boolean {
        val end = net.now + ms
        while (net.now < end) {
            if (traffic) nodes.forEach { sendFrom(it) }
            val done = net.runUntil(minOf(end, net.now + 500)) {
                nodes.firstOrNull { it.room.state == RoomState.HOSTING && it.room.roster.members.size == 1 }?.let { loneHost = "${it.name} at ${net.now}" }
                until()
            }
            if (done) return true
        }
        return until()
    }

    /** Sends the next numbered message; returns false while the node is cut off. */
    fun sendFrom(n: SimNetwork.Node): Boolean {
        if (n.room.state != RoomState.CONNECTED && n.room.state != RoomState.HOSTING) return false
        val k = sent.merge(n, 1, Int::plus)
        n.room.send(1, "${n.name}#$k".encodeToByteArray(), true, net.now)
        return true
    }

    fun numbersFrom(sender: SimNetwork.Node, at: SimNetwork.Node): List<Int> =
        at.texts().filter { it.startsWith("${sender.name}#") }.map { it.substringAfter('#').toInt() }

    /**
     * Null if everything that is sent from now on arrives everywhere, and nothing ever arrived twice
     * or out of order. If a link drops meanwhile, only the second half is checked.
     */
    fun trafficProblem(): String? {
        val before = HashMap(sent)
        val drops = linkDrops()
        run(3_000, traffic = true)
        run(9_000)
        val calm = linkDrops() == drops
        for (to in nodes) for (from in nodes - to) {
            val got = numbersFrom(from, to)
            if (got != got.sorted().distinct()) return "${to.name} got ${from.name}'s messages twice or out of order: $got"
            val want = ((before[from] ?: 0) + 1..(sent[from] ?: 0)).toList()
            if (calm && !got.containsAll(want)) return "${to.name} misses ${want - got.toSet()} of ${from.name}"
        }
        return null
    }

    private fun linkDrops() = nodes.sumOf { n -> n.events.count { " link_down " in it } }

    fun describe() = nodes.joinToString { n -> "${n.name}#${n.room.memberId}:${n.room.state}/host ${n.room.hostId}/${n.room.roster.members.map { it.memberId }}" }
}
