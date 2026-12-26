package dev.offlineengine.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReliabilityTest {
    private fun k(seq: Long) = RetransmitQueue.Key(1, seq)
    private fun b(i: Int) = byteArrayOf(i.toByte())

    @Test
    fun sendsImmediatelyAndStopsAfterAck() {
        val q = RetransmitQueue()
        assertNotNull(q.offer(k(1), b(1), nowMs = 0, rtoMs = 100))
        assertTrue(q.ack(k(1)))
        assertFalse(q.ack(k(1)), "second ACK is a duplicate")
        assertTrue(q.poll(10_000, 100).send.isEmpty())
    }

    @Test
    fun retransmitsWithCappedBackoffThenAbandonsAfter10s() {
        val q = RetransmitQueue(maxBackoffMs = 2_000, giveUpMs = 10_000)
        q.offer(k(1), b(1), 0, 100)
        val sendTimes = mutableListOf<Long>()
        var abandonedAt: Long? = null
        for (t in 0L..20_000L step 10) {
            val p = q.poll(t, 100)
            if (p.send.isNotEmpty()) sendTimes += t
            if (p.abandoned.isNotEmpty()) { abandonedAt = t; break }
        }
        // waits 100, 200, 400, 800, 1600, then capped at 2000 ms
        assertEquals(listOf(100L, 300L, 700L, 1500L, 3100L, 5100L, 7100L, 9100L), sendTimes)
        assertEquals(11_100L, abandonedAt, "abandoned at the first check after 10 s")
    }

    @Test
    fun drainReturnsUnackedOldestFirstAndDuplicateOffersAreIgnored() {
        val q = RetransmitQueue(window = 1)
        q.offer(k(1), b(1), 0, 100)
        q.offer(k(2), b(2), 0, 100)
        assertNull(q.offer(k(1), b(1), 0, 100), "already queued")
        assertEquals(listOf(1L, 2L), q.drain().map { it.first.seq })
        assertEquals(0, q.inFlightCount + q.backlogCount)
    }

    @Test
    fun windowLimitsInFlightAndBacklogDrainsOnAck() {
        val q = RetransmitQueue(window = 2)
        assertNotNull(q.offer(k(1), b(1), 0, 100))
        assertNotNull(q.offer(k(2), b(2), 0, 100))
        assertNull(q.offer(k(3), b(3), 0, 100), "window full: goes to backlog")
        assertEquals(1, q.backlogCount)
        q.ack(k(1))
        val p = q.poll(1, 100)
        assertEquals(listOf(3), p.send.map { it[0].toInt() })
        assertEquals(2, q.inFlightCount)
        assertEquals(0, q.backlogCount)
    }

    @Test
    fun keepsFifoWhenBacklogIsNotEmpty() {
        val q = RetransmitQueue(window = 1)
        q.offer(k(1), b(1), 0, 100)
        assertNull(q.offer(k(2), b(2), 0, 100))
        q.ack(k(1))
        assertNull(q.offer(k(3), b(3), 0, 100), "must not overtake the waiting frame")
        assertEquals(listOf(2), q.poll(1, 100).send.map { it[0].toInt() })
    }

    @Test
    fun ackBatcherFlushesAfterDelayOrWhenFull() {
        val a = AckBatcher(maxDelayMs = 20)
        a.add(AckEntry(1, 1), 0)
        assertNull(a.poll(10))
        assertEquals(listOf(AckEntry(1, 1)), a.poll(20)!!.entries)
        repeat(40) { a.add(AckEntry(2, it.toLong()), 100) }
        assertEquals(32, a.poll(100)!!.entries.size, "full batch goes at once")
        assertEquals(8, a.size)
    }

    @Test
    fun ackBatcherIgnoresDuplicates() {
        val a = AckBatcher()
        a.add(AckEntry(1, 5), 0)
        a.add(AckEntry(1, 5), 0)
        assertEquals(1, a.size)
    }

    @Test
    fun inOrderBufferReordersAndDropsDuplicates() {
        val buf = InOrderBuffer(settleMs = 0)
        assertEquals(listOf(1), buf.accept(1, b(1), 0).second.map { it[0].toInt() })
        assertEquals(0, buf.accept(3, b(3), 0).second.size)
        assertEquals(0, buf.accept(4, b(4), 0).second.size)
        val (status, out) = buf.accept(2, b(2), 0)
        assertEquals(InOrderBuffer.Status.DELIVERED_OR_HELD, status)
        assertEquals(listOf(2, 3, 4), out.map { it[0].toInt() })
        assertEquals(InOrderBuffer.Status.DUPLICATE, buf.accept(3, b(3), 0).first)
    }

    @Test
    fun settleTimeSurvivesReorderingAtTheStart() {
        val buf = InOrderBuffer(settleMs = 300)
        assertEquals(0, buf.accept(2, b(2), 0).second.size, "held while settling")
        assertEquals(0, buf.accept(1, b(1), 120).second.size)
        assertEquals(0, buf.poll(299).size)
        assertEquals(listOf(1, 2), buf.poll(300).map { it[0].toInt() }, "baseline = lowest held")
        assertEquals(listOf(3), buf.accept(3, b(3), 400).second.map { it[0].toInt() })
    }

    @Test
    fun lateJoinerStartsWhereTheSenderIs() {
        val buf = InOrderBuffer(settleMs = 300)
        buf.accept(500, b(0), 0)
        assertEquals(1, buf.poll(300).size)
        assertEquals(InOrderBuffer.Status.DUPLICATE, buf.accept(499, b(0), 400).first)
    }

    @Test
    fun settleWorksAcrossWraparound() {
        val buf = InOrderBuffer(settleMs = 100)
        buf.accept(0, b(1), 0)
        buf.accept(0xFFFF, b(9), 10)
        assertEquals(listOf(9, 1), buf.poll(100).map { it[0].toInt() }, "65535 comes before 0 after the wrap")
    }

    @Test
    fun baselineFromTheRosterNeedsNoSettleTime() {
        val buf = InOrderBuffer()
        buf.setBaseline(41, 0)
        assertEquals(0, buf.accept(42, b(2), 0).second.size, "held: 41 is expected first")
        assertEquals(listOf(1, 2), buf.accept(41, b(1), 0).second.map { it[0].toInt() })
    }

    @Test
    fun staleHoleIsSkippedAfterTheGapTime() {
        val buf = InOrderBuffer(gapSkipMs = 5_000)
        buf.setBaseline(1, 0)
        buf.accept(1, b(1), 0)
        buf.accept(3, b(3), 100) // 2 is missing: hole starts
        buf.accept(4, b(4), 200)
        assertEquals(0, buf.poll(5_099).size)
        assertEquals(listOf(3, 4), buf.poll(5_100).map { it[0].toInt() })
        assertEquals(1, buf.skipped)
        assertEquals(InOrderBuffer.Status.DUPLICATE, buf.accept(2, b(2), 6_000).first, "too late now")
    }

    @Test
    fun defaultGapSkipOutlastsTheRetransmitGiveUp() {
        val buf = InOrderBuffer()
        buf.setBaseline(1, 0)
        buf.accept(3, b(3), 0)
        assertEquals(0, buf.poll(10_999).size, "still waiting: the frame may be on its last retry")
        assertEquals(1, buf.poll(11_000).size)
    }

    @Test
    fun holeThatFillsInTimeIsNotSkipped() {
        val buf = InOrderBuffer(gapSkipMs = 5_000)
        buf.setBaseline(1, 0)
        buf.accept(2, b(2), 0)
        assertEquals(listOf(1, 2), buf.accept(1, b(1), 4_000).second.map { it[0].toInt() })
        assertEquals(0, buf.poll(10_000).size)
        assertEquals(0, buf.skipped)
    }

    @Test
    fun inOrderBufferRejectsTooFarAhead() {
        val buf = InOrderBuffer(capacity = 64, settleMs = 0)
        buf.accept(1, b(0), 0) // expected is now 2
        assertEquals(InOrderBuffer.Status.TOO_FAR_AHEAD, buf.accept(66, b(0), 0).first)
        assertEquals(InOrderBuffer.Status.DELIVERED_OR_HELD, buf.accept(65, b(0), 0).first)
    }

    @Test
    fun inOrderBufferWrapsAround() {
        val buf = InOrderBuffer(settleMs = 0)
        var delivered = 0
        var rel = 1
        repeat(70_000) {
            delivered += buf.accept(rel, b(0), 0).second.size
            rel = (rel + 1) and 0xFFFF
        }
        assertEquals(70_000, delivered)
    }

    @Test
    fun skippedRelSeqsAreNotWaitedForAlsoAcrossTheWrap() {
        val buf = InOrderBuffer()
        buf.setBaseline(65_534, 0)
        assertTrue(buf.accept(2, b(2), 0).second.isEmpty(), "65534..1 are missing")
        val (missing, out) = buf.skip(SkipRange(65_533, 5), 10)
        assertEquals(listOf(SkipRange(65_534, 4)), missing, "65533 is behind the baseline")
        assertEquals(listOf(2), out.map { it[0].toInt() })
        assertEquals(3, buf.nextExpected)
        assertEquals(0, buf.skipped, "not counted as a lost frame")
    }

    @Test
    fun aSkipBeforeItsTurnOrBeforeTheBaselineStillCounts() {
        val buf = InOrderBuffer()
        buf.skip(SkipRange(6, 2), 0)
        buf.setBaseline(5, 0)
        assertEquals(1, buf.accept(5, b(5), 0).second.size)
        assertEquals(8, buf.nextExpected)
        assertTrue(buf.accept(9, b(9), 0).second.isEmpty())
        assertEquals(listOf(SkipRange(8, 1)), buf.skip(SkipRange(8, 2), 0).first, "9 is here already")
        assertEquals(10, buf.nextExpected)
    }

    @Test
    fun aHoleBeforeSkippedRelSeqsIsGivenUpToo() {
        val buf = InOrderBuffer(gapSkipMs = 5_000)
        buf.setBaseline(4, 0)
        buf.skip(SkipRange(5, 7), 100) // 4 is missing, and there is nothing to hold
        buf.poll(5_099)
        assertEquals(4, buf.nextExpected)
        buf.poll(5_100)
        assertEquals(12, buf.nextExpected)
        assertEquals(1, buf.accept(12, b(12), 6_000).second.size, "no second wait")
    }

    @Test
    fun skipRangesThatCoverEverythingDoNotHang() {
        val buf = InOrderBuffer()
        for (i in 0 until 4) buf.skip(SkipRange(i * 0x4000, 0x4000), 0)
        buf.setBaseline(1, 0)
        assertNotNull(buf.nextExpected)
    }

    @Test
    fun rttEstimatorRto() {
        val r = RttEstimator()
        assertEquals(300, r.rtoMs, "initial RTO before any sample")
        r.update(20.0)
        assertEquals(100, r.rtoMs, "floor of 100 ms")
        repeat(50) { r.update(200.0) }
        assertTrue(r.rtoMs in 390..400)
    }

    @Test
    fun seqCounterStartsAtOne() {
        val s = SeqCounter()
        assertEquals(1, s.next())
        assertEquals(2, s.next())
    }
}
