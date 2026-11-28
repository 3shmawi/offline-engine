package dev.offlineengine.spike

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MetricsTest {
    @Test
    fun `percentile uses nearest rank`() {
        val xs = (1..100).map { it.toDouble() }
        assertEquals(50.0, Metrics.percentile(xs, 0.5)!!, 0.0)
        assertEquals(95.0, Metrics.percentile(xs, 0.95)!!, 0.0)
        assertNull(Metrics.percentile(emptyList(), 0.5))
    }

    @Test
    fun `echo loss is judged after the timeout`() {
        val m = Metrics(echoTimeoutMicros = 1_000)
        for (seq in 0 until 10) m.onSent("p", seq, sentMicros = 0, bytes = 70)
        for (seq in 0 until 8) m.onEcho("p", seq, sentMicros = 0, nowMicros = 500)
        val early = m.snapshot(nowMicros = 600)
        assertNull("nothing matured yet", early.echoLossPct)
        assertEquals(8, early.echoRecv)
        assertEquals(0.5, early.rttP50Ms!!, 1e-9)
        val late = m.snapshot(nowMicros = 2_000)
        assertEquals(20.0, late.echoLossPct!!, 1e-9)
    }

    @Test
    fun `late echoes after maturity do not count`() {
        val m = Metrics(echoTimeoutMicros = 1_000)
        m.onSent("p", 0, 0, 70)
        m.snapshot(2_000)
        m.onEcho("p", 0, 0, 2_500)
        assertEquals(0, m.snapshot(3_000).echoRecv)
    }

    @Test
    fun `loss is tracked per peer`() {
        val m = Metrics(echoTimeoutMicros = 1)
        m.onSent("a", 0, 0, 70)
        m.onSent("b", 0, 0, 70)
        m.onEcho("a", 0, 0, 0)
        assertEquals(50.0, m.snapshot(10).echoLossPct!!, 1e-9)
    }

    @Test
    fun `stream gaps count as loss and jitter is zero for steady arrival`() {
        val m = Metrics()
        val seqs = listOf(0, 1, 2, 5, 6) // 3 and 4 lost
        for (s in seqs) m.onStreamPacket(origin = 1, seq = s, sentMicros = s * 20_000L, arrivalMicros = s * 20_000L + 5_000)
        val snap = m.snapshot(1_000_000)
        assertEquals(5, snap.fwdRecv)
        assertEquals(100.0 * 2 / 7, snap.fwdLossPct!!, 1e-9)
        assertEquals(0.0, snap.fwdJitterMs!!, 1e-9)
    }

    @Test
    fun `counters reset each window`() {
        val m = Metrics()
        m.onRx(10)
        m.onTx(20)
        val first = m.snapshot(0)
        assertEquals(10L, first.rxBytes)
        assertEquals(20L, first.txBytes)
        val second = m.snapshot(1)
        assertEquals(0L, second.rxBytes)
        assertNull(second.fwdLossPct)
    }
}
