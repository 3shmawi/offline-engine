package dev.offlineengine.spike

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SpikeCore's RangeTestTests holds the same cases: both phones must follow one timetable and one verdict. */
class RangeTestTest {
    private fun snap(rx: Long = 4600, rtt: Double? = 20.0) =
        Snapshot(50, 50, rtt, rtt, rtt, 0.0, 0, null, null, rx, 4600, if (rtt == null) emptyList() else List(50) { rtt })

    /**
     * Feeds one second at a time until the test ends; returns the seconds that beeped. The other
     * phone sends 50 packets a second; [delayMs] gives the delay of each by its number (null = lost).
     */
    private fun RangeTest.walk(
        from: Int = 0,
        until: Int = 2_000,
        second: (Int) -> Snapshot = { snap() },
        delayMs: (Int) -> Int? = { 10 },
    ): List<Int> {
        val beeps = mutableListOf<Int>()
        var t = from
        while (!finished && t < until) {
            for (seq in (t - 1) * 50 until t * 50) {
                val delay = delayMs(seq) ?: continue
                arrival(7, seq, seq * 20_000L + 5_000_000_000, seq * 20_000L + delay * 1_000L)
            }
            if (add(second(t), 1, -60, t.toDouble())) beeps += t
            t++
        }
        return beeps
    }

    private fun RangeTest.lines() = result().lines()

    @Test
    fun `good link passes every stop and beeps at each one and at the end`() {
        val r = RangeTest(copies = 0)
        r.walk(until = 10, second = { snap(rx = 0) })
        assertTrue(r.status.startsWith("Waiting"))
        assertEquals(listOf(10, 190, 370, 550, 730), r.walk(from = 10))
        assertTrue(r.finished)
        assertEquals(
            listOf("10 m pocket", "30 m pocket", "50 m handlebar", "50 m pocket")
                .map { "✅ $it: voice lost 0.0%, round trip p95 20 ms, signal -60 dBm" },
            r.lines().take(4),
        )
    }

    @Test
    fun `only the measuring part of a stop is labelled and counted`() {
        val r = RangeTest(copies = 0)
        val labelled = mutableListOf<Int>()
        // Nothing arrives while walking and in the last 5 s, when the other phone may be ahead.
        r.walk(
            second = { t -> if (r.stop.isNotEmpty()) labelled += t - 1; snap() },
            delayMs = { seq -> if (seq / 50 % 180 in 39 until 174) 10 else null },
        )
        assertEquals(4 * 135, labelled.size)
        assertEquals(40, labelled.first() % 180)
        assertEquals(174, labelled.last() % 180)
        assertEquals(4, r.lines().count { it.contains("voice lost 0.0%") })
    }

    @Test
    fun `backup copies repair single losses, not long gaps`() {
        val everyThird = { seq: Int -> if (seq % 3 == 0) null else 10 }
        assertTrue(RangeTest(copies = 0).apply { walk(delayMs = everyThird) }.lines()[0].startsWith("❌ 10 m pocket: voice lost 33.3%"))
        assertTrue(RangeTest(copies = 3).apply { walk(delayMs = everyThird) }.lines()[0].startsWith("✅ 10 m pocket: voice lost 0.0%"))
        val gaps = RangeTest(copies = 3).apply { walk(delayMs = { if (it % 50 < 8) null else 10 }) }
        assertTrue(gaps.result(), gaps.lines()[0].startsWith("❌ 10 m pocket: voice lost 10.0%")) // 5 of 8 stay lost
    }

    @Test
    fun `voice later than the wait is lost`() {
        val late = { by: Int -> { seq: Int -> if (seq % 10 == 0) 10 + by else 10 } }
        assertTrue(RangeTest(copies = 0).apply { walk(delayMs = late(140)) }.lines()[0].contains("voice lost 0.0%"))
        assertTrue(RangeTest(copies = 0).apply { walk(delayMs = late(141)) }.lines()[0].contains("voice lost 10.0%"))
    }

    @Test
    fun `loss targets are 2 percent at 10 m and 5 percent further away`() {
        val r = RangeTest(copies = 0)
        r.walk(delayMs = { if (it % 25 == 0) null else 10 }) // 4 %
        assertEquals(listOf("❌", "✅", "✅", "✅"), r.lines().take(4).map { it.take(1) })
    }

    @Test
    fun `slow link fails and a dead stop says so`() {
        val r = RangeTest(copies = 0)
        r.walk(
            second = { t -> if (t >= 540) snap(rx = 0, rtt = null) else snap(rtt = 301.0) },
            delayMs = { if (it >= 540 * 50) null else 10 },
        )
        assertTrue(r.result(), r.lines()[0].startsWith("❌ 10 m pocket: voice lost 0.0%, round trip p95 301 ms"))
        assertEquals("❌ 50 m pocket: nothing got through", r.lines()[3])
    }

    @Test
    fun `time without a connection or with the app stopped counts as lost`() {
        val r = RangeTest(copies = 0)
        r.walk(until = 60)
        r.walk(from = 87) // no time at all for 27 of the 135 s
        assertTrue(r.result(), r.lines()[0].startsWith("❌ 10 m pocket: voice lost 20.0%"))
        assertTrue(r.result(), r.lines()[1].startsWith("✅"))
    }

    @Test
    fun `gives up when the phones never connect`() {
        val r = RangeTest(copies = 0)
        assertEquals(listOf(180), r.walk(second = { snap(rx = 0) }, delayMs = { null }))
        assertTrue(r.finished)
        assertTrue(r.result().contains("never connected"))
        assertFalse(r.add(snap(), 1, null, 181.0))
    }
}
