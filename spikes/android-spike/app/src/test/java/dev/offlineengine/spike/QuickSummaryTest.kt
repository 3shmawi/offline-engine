package dev.offlineengine.spike

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickSummaryTest {
    private fun snap(sent: Int = 50, echo: Int = 50, loss: Double? = 0.0, p95: Double? = 40.0, rx: Long = 4600) =
        Snapshot(sent, echo, 20.0, p95, p95, loss, 0, null, null, rx, 4600, List(if (p95 == null) 0 else echo) { p95!! })

    @Test
    fun `good run passes`() {
        val q = QuickSummary()
        repeat(2) { q.add(snap(sent = 0, echo = 0, loss = null, p95 = null), peers = 0) }
        repeat(178) { q.add(snap(), peers = 1) }
        val r = q.result()
        assertTrue(r.text(), r.pass)
    }

    @Test
    fun `never connected fails`() {
        val q = QuickSummary()
        repeat(180) { q.add(snap(sent = 0, echo = 0, loss = null, p95 = null), peers = 0) }
        val r = q.result()
        assertFalse(r.pass)
        assertTrue(r.text().contains("never connected"))
    }

    @Test
    fun `high loss and latency fail`() {
        val q = QuickSummary()
        repeat(180) { q.add(snap(loss = 5.0, p95 = 400.0), peers = 1) }
        val r = q.result()
        assertFalse(r.pass)
        assertTrue(r.text().contains("packet loss"))
        assertTrue(r.text().contains("round trip"))
    }

    @Test
    fun `slow connect and drops fail`() {
        val q = QuickSummary()
        repeat(30) { q.add(snap(sent = 0, echo = 0, loss = null, p95 = null), peers = 0) }
        repeat(100) { q.add(snap(), peers = 1) }
        repeat(50) { q.add(snap(sent = 0, echo = 0, loss = null, p95 = null), peers = 0) }
        val text = q.result().text()
        assertTrue(text.contains("connected after 31 s"))
        assertTrue(text.contains("connected only"))
    }

    @Test
    fun `host does not judge connect time`() {
        val q = QuickSummary(judgeConnectTime = false)
        repeat(30) { q.add(snap(sent = 0, echo = 0, loss = null, p95 = null, rx = 0), peers = 0) }
        repeat(150) { q.add(snap(), peers = 1) }
        assertTrue(q.result().text(), q.result().pass)
    }

    @Test
    fun `other phone finishing first is not loss`() {
        val q = QuickSummary()
        repeat(160) { q.add(snap(), peers = 1) }
        repeat(16) { q.add(snap(echo = 0, loss = 100.0, p95 = null, rx = 0), peers = 1) }
        val r = q.result()
        assertTrue(r.text(), r.pass)
        assertTrue(r.text().contains("silent for the last 16 s"))
    }

    @Test
    fun `p95 covers all packets, not the per-second p95s`() {
        val q = QuickSummary()
        // 10 % of the seconds have 3 slow packets of 50: 0.6 % of all packets.
        repeat(162) { q.add(snap(p95 = 120.0), peers = 1) }
        repeat(18) { q.add(snap(p95 = 160.0).copy(rttsMs = List(47) { 80.0 } + List(3) { 160.0 }), peers = 1) }
        val r = q.result()
        assertTrue(r.text(), r.pass)
        assertTrue(r.text().contains("round trip p95: 120 ms"))
    }

    @Test
    fun `more than 5 percent slow packets fail`() {
        val q = QuickSummary()
        repeat(180) { q.add(snap().copy(rttsMs = List(47) { 80.0 } + List(3) { 150.2 }), peers = 1) }
        assertTrue(q.result().text().contains("round trip p95 151 ms (target"))
    }

    @Test
    fun `silence in the middle or a long dead end is loss`() {
        val gap = QuickSummary()
        repeat(80) { gap.add(snap(), peers = 1) }
        repeat(16) { gap.add(snap(echo = 0, loss = 100.0, p95 = null, rx = 0), peers = 1) }
        repeat(80) { gap.add(snap(), peers = 1) }
        assertTrue(gap.result().text().contains("packet loss"))
        val dead = QuickSummary()
        repeat(120) { dead.add(snap(), peers = 1) }
        repeat(60) { dead.add(snap(echo = 0, loss = 100.0, p95 = null, rx = 0), peers = 1) }
        assertTrue(dead.result().text().contains("packet loss"))
    }
}
