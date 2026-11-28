package dev.offlineengine.spike

import org.junit.Assert.assertEquals
import org.junit.Test

private class FakeLink(override val id: String) : Link {
    val sent = mutableListOf<Packet>()
    override fun send(packet: ByteArray) {
        sent += Packet.decode(packet)
    }
}

class NodeTest {
    private var now = 0L
    private val clock = { now }

    @Test
    fun `host echoes member data and forwards it to other members`() {
        val host = Node(nodeId = 100, role = Role.HOST, metrics = Metrics(), clockMicros = clock)
        val a = FakeLink("a")
        val b = FakeLink("b")
        host.onLinkUp(a)
        host.onLinkUp(b)
        a.sent.clear(); b.sent.clear()

        val data = Packet(Packet.DATA, origin = 1, seq = 5, sentMicros = 42, padLen = 48).encode()
        host.onReceive(a, data)

        assertEquals(listOf(Packet(Packet.ECHO, 1, 5, 42, 0)), a.sent)
        assertEquals(listOf(Packet(Packet.DATA, 1, 5, 42, 48)), b.sent)
    }

    @Test
    fun `member echoes only host data`() {
        val member = Node(nodeId = 1, role = Role.MEMBER, metrics = Metrics(), clockMicros = clock)
        val host = FakeLink("host")
        member.onLinkUp(host, sendHello = false)
        member.onReceive(host, Packet(Packet.HELLO, 100, 0, 0).encode())
        assertEquals(100, member.hostId)

        member.onReceive(host, Packet(Packet.DATA, 100, 1, 7).encode())
        member.onReceive(host, Packet(Packet.DATA, 2, 1, 7).encode()) // forwarded from another member
        assertEquals(listOf(Packet(Packet.ECHO, 100, 1, 7, 0)), host.sent)
    }

    @Test
    fun `tick sends data to every link and echo closes the loop`() {
        val metrics = Metrics(echoTimeoutMicros = 1_000)
        val host = Node(nodeId = 100, role = Role.HOST, metrics = metrics, clockMicros = clock)
        val a = FakeLink("a")
        host.onLinkUp(a, sendHello = false)
        host.packetSize = 70
        now = 1_000
        host.tick()
        val sent = a.sent.single()
        assertEquals(Packet(Packet.DATA, 100, 0, 1_000, 48), sent)

        now = 31_000
        host.onReceive(a, sent.toEcho().encode())
        val snap = metrics.snapshot(now)
        assertEquals(1, snap.sent)
        assertEquals(1, snap.echoRecv)
        assertEquals(30.0, snap.rttP50Ms!!, 1e-9)
    }

    @Test
    fun `host answers hello so udp members learn its id`() {
        val host = Node(nodeId = 100, role = Role.HOST, metrics = Metrics(), clockMicros = clock)
        val a = FakeLink("udp:a")
        host.onReceive(a, Packet(Packet.HELLO, 1, 0, 0).encode())
        assertEquals(Packet.HELLO, a.sent.single().type)
        assertEquals(100, a.sent.single().origin)
        assertEquals(1, host.peerCount)
    }

    @Test
    fun `garbage is reported not thrown`() {
        val events = mutableListOf<String>()
        val node = Node(1, Role.MEMBER, Metrics(), clock, events = { e, _ -> events += e })
        node.onReceive(FakeLink("x"), byteArrayOf(1, 2, 3))
        assertEquals(listOf("error"), events)
    }

    @Test
    fun `no traffic when sending is off`() {
        val node = Node(1, Role.MEMBER, Metrics(), clock)
        val l = FakeLink("h")
        node.onLinkUp(l, sendHello = false)
        node.sending = false
        node.tick()
        assertEquals(0, l.sent.size)
    }
}
