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
    fun retransmitsWithBackoffThenAbandons() {
        val q = RetransmitQueue(maxTransmissions = 5)
        q.offer(k(1), b(1), 0, 100)
        val sendTimes = mutableListOf<Long>()
        var abandonedAt: Long? = null
        for (t in 0L..10_000L step 10) {
            val p = q.poll(t, 100)
            if (p.send.isNotEmpty()) sendTimes += t
            if (p.abandoned.isNotEmpty()) { abandonedAt = t; break }
        }
        // first send at 0, then retries after 100, 200, 400, 800 ms (RTO doubles each time)
        assertEquals(listOf(100L, 300L, 700L, 1500L), sendTimes)
        assertEquals(3100L, abandonedAt, "gives up one doubled RTO after the 5th transmission")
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
        val buf = InOrderBuffer()
        assertEquals(0, buf.accept(2, b(2)).second.size)
        assertEquals(0, buf.accept(3, b(3)).second.size)
        val (status, out) = buf.accept(1, b(1))
        assertEquals(InOrderBuffer.Status.DELIVERED_OR_HELD, status)
        assertEquals(listOf(1, 2, 3), out.map { it[0].toInt() })
        assertEquals(InOrderBuffer.Status.DUPLICATE, buf.accept(2, b(2)).first)
    }

    @Test
    fun inOrderBufferRejectsTooFarAhead() {
        val buf = InOrderBuffer(capacity = 64)
        assertEquals(InOrderBuffer.Status.TOO_FAR_AHEAD, buf.accept(65, b(0)).first)
        assertEquals(InOrderBuffer.Status.DELIVERED_OR_HELD, buf.accept(64, b(0)).first)
    }

    @Test
    fun inOrderBufferWrapsAround() {
        val buf = InOrderBuffer()
        var delivered = 0
        var rel = 1
        repeat(70_000) {
            delivered += buf.accept(rel, b(0)).second.size
            rel = (rel + 1) and 0xFFFF
        }
        assertEquals(70_000, delivered)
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
