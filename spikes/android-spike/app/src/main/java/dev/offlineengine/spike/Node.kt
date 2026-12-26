package dev.offlineengine.spike

import java.util.concurrent.ConcurrentHashMap

/** A connection to one peer, provided by a transport (BLE L2CAP or UDP). */
interface Link {
    val id: String

    /** Sends one probe packet. Must not block for long; drop when congested. */
    fun send(packet: ByteArray)
}

enum class Role { HOST, MEMBER }

/**
 * Transport-independent probe logic (spikes/PROTOCOL.md → Roles).
 * Transports call [onLinkUp], [onLinkDown] and [onReceive]; a timer calls [tick].
 */
class Node(
    val nodeId: Int,
    val role: Role,
    private val metrics: Metrics,
    private val clockMicros: () -> Long,
    private val events: (String, String) -> Unit = { _, _ -> },
    /** Called for every DATA packet from another device: origin, seq, sentMicros, arrival. */
    private val onArrival: ((Int, Int, Long, Long) -> Unit)? = null,
) {
    private val links = ConcurrentHashMap<String, Link>()
    private var seq = 0

    @Volatile var packetSize: Int = 70
    @Volatile var sending: Boolean = true

    /** Member only: the host's node ID once its HELLO arrived. */
    @Volatile var hostId: Int? = null
        private set

    val peerCount: Int get() = links.size

    fun onLinkUp(link: Link, sendHello: Boolean = true) {
        links[link.id] = link
        events("peer_connected", link.id)
        if (sendHello) sendTo(link, Packet(Packet.HELLO, nodeId, 0, clockMicros()).encode())
    }

    fun onLinkDown(linkId: String) {
        if (links.remove(linkId) != null) events("peer_disconnected", linkId)
        if (role == Role.MEMBER && links.isEmpty()) hostId = null
    }

    fun hasLink(linkId: String): Boolean = links.containsKey(linkId)

    /** Called by the send timer, typically every 20 ms. */
    fun tick() {
        if (!sending || links.isEmpty()) return
        val now = clockMicros()
        val packet = Packet(Packet.DATA, nodeId, seq++, now, Packet.padFor(packetSize)).encode()
        for (link in links.values) {
            metrics.onSent(link.id, seq - 1, now, packet.size)
            safeSend(link, packet)
        }
    }

    fun onReceive(from: Link, bytes: ByteArray, length: Int = bytes.size) {
        val now = clockMicros()
        metrics.onRx(length)
        val p = try {
            Packet.decode(bytes, length)
        } catch (e: IllegalArgumentException) {
            events("error", "decode from ${from.id}: ${e.message}")
            return
        }
        if (!links.containsKey(from.id)) links[from.id] = from
        when (p.type) {
            Packet.HELLO -> onHello(from, p)
            Packet.ECHO -> if (p.origin == nodeId) metrics.onEcho(from.id, p.seq, p.sentMicros, now)
            Packet.DATA -> onData(from, p, bytes, length, now)
        }
    }

    private fun onHello(from: Link, p: Packet) {
        if (role == Role.HOST) {
            // UDP members announce themselves with HELLO; answer so they learn our ID.
            sendTo(from, Packet(Packet.HELLO, nodeId, 0, clockMicros()).encode())
        } else if (hostId != p.origin) {
            hostId = p.origin
            events("host_identified", "%08x".format(p.origin))
        }
    }

    private fun onData(from: Link, p: Packet, bytes: ByteArray, length: Int, now: Long) {
        if (p.origin == nodeId) return
        onArrival?.invoke(p.origin, p.seq, p.sentMicros, now)
        if (role == Role.HOST) {
            sendTo(from, p.toEcho().encode())
            metrics.onStreamPacket(p.origin, p.seq, p.sentMicros, now)
            val raw = if (length == bytes.size) bytes else bytes.copyOf(length)
            for (link in links.values) if (link.id != from.id) sendTo(link, raw)
        } else if (p.origin == hostId) {
            sendTo(from, p.toEcho().encode())
        } else {
            metrics.onStreamPacket(p.origin, p.seq, p.sentMicros, now)
        }
    }

    private fun sendTo(link: Link, packet: ByteArray) {
        metrics.onTx(packet.size)
        safeSend(link, packet)
    }

    private fun safeSend(link: Link, packet: ByteArray) {
        try {
            link.send(packet)
        } catch (e: Exception) {
            events("error", "send to ${link.id}: ${e.message}")
        }
    }
}
