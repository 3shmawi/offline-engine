package dev.offlineengine.spike

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickSummaryTest {
    private fun snap(sent: Int = 50, echo: Int = 50, loss: Double? = 0.0, p95: Double? = 40.0) =
        Snapshot(sent, echo, 20.0, p95, p95, loss, 0, null, null, 0, 0)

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
}
