package dev.offlineengine.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class ReceiverTest {
    private val keys = RoomKeys(ByteArray(16) { it.toByte() }, ByteArray(32) { (0x20 + it).toByte() }, JvmCrypto)
    private val codec = FrameCodec(keys, JvmCrypto)

    private fun data(seq: Long, relSeq: Int, text: String, sender: Int = 3): ByteArray {
        val p = byteArrayOf((relSeq ushr 8).toByte(), relSeq.toByte(), 16) + text.encodeToByteArray()
        return codec.seal(Frame(Frame.FLAG_ACK_REQUESTED, keys.roomTag, sender, 0, Channels.DATA_RELIABLE, seq, p))
    }

    private fun Receiver.Result.texts() =
        (this as Receiver.Result.Fresh).deliveries.map { String((it as Receiver.Delivery.Data).bytes) }

    /** Receives the first frame of a stream and lets its 300 ms settle time pass. */
    private fun Receiver.start(f: ByteArray, nowMs: Long = 0): List<String> {
        receive("l", f, nowMs)
        return pollOrdered(nowMs + 300).map { String((it as Receiver.Delivery.Data).bytes) }
    }

    @Test
    fun reliableDataIsDeliveredInOrderAndAcked() {
        val r = Receiver(codec)
        assertEquals(listOf("a"), r.start(data(10, 1, "a")))
        assertEquals(listOf(AckEntry(3, 10)), r.pollAck("l", 300)!!.entries)
        assertEquals(emptyList(), r.receive("l", data(12, 3, "c"), 301).texts())
        assertNull(r.pollAck("l", 305), "batched for up to 20 ms")
        assertEquals(listOf("b", "c"), r.receive("l", data(11, 2, "b"), 302).texts())
        assertEquals(setOf(AckEntry(3, 11), AckEntry(3, 12)), r.pollAck("l", 400)!!.entries.toSet())
    }

    @Test
    fun duplicateIsReAckedButNotRedelivered() {
        val r = Receiver(codec)
        val f = data(10, 1, "a")
        assertEquals(listOf("a"), r.start(f))
        r.pollAck("l", 100) // first ACK goes out... and is lost
        assertEquals(Receiver.Result.Duplicate, r.receive("l", f, 200))
        assertEquals(listOf(AckEntry(3, 10)), r.pollAck("l", 300)!!.entries)
    }

    @Test
    fun tooFarAheadIsNotAckedAndStillAcceptedLater() {
        val r = Receiver(codec)
        r.start(data(1, 1, "x"))
        r.pollAck("l", 400)
        val far = data(400, 300, "late") // relSeq 300 while expecting 2: outside the 256 buffer
        assertIs<Receiver.Result.Dropped>(r.receive("l", far, 500))
        assertNull(r.pollAck("l", 1_000))
        for (rel in 2..299) r.receive("l", data(rel.toLong(), rel, "x"), 1_000)
        assertEquals(listOf("late"), r.receive("l", far, 2_000).texts(), "the retransmission is accepted, not treated as a replay")
    }

    @Test
    fun unreliableIsDeliveredAndNeverAcked() {
        val r = Receiver(codec)
        val f = codec.seal(Frame(0, keys.roomTag, 3, 0, Channels.DATA_UNRELIABLE, 5, byteArrayOf(7) + "pos".encodeToByteArray()))
        val d = (r.receive("l", f, 0) as Receiver.Result.Fresh).deliveries.single() as Receiver.Delivery.Data
        assertEquals(7, d.appChannel)
        assertEquals("pos", String(d.bytes))
        assertNull(r.pollAck("l", 1_000))
    }

    @Test
    fun controlIsDecodedAndMalformedIsCounted() {
        val r = Receiver(codec)
        val ping = codec.seal(Frame(0, keys.roomTag, 2, 0, Channels.CONTROL, 1, Control.encode(Control.Ping(9, 42))))
        val d = (r.receive("l", ping, 0) as Receiver.Result.Fresh).deliveries.single()
        assertEquals(Receiver.Delivery.ControlMsg(2, Control.Ping(9, 42)), d)
        val junk = codec.seal(Frame(0, keys.roomTag, 2, 0, Channels.CONTROL, 2, byteArrayOf(Control.JOIN_REQ.toByte(), 1)))
        assertIs<Receiver.Result.Dropped>(r.receive("l", junk, 0))
        assertEquals(1, r.drops["MALFORMED_CONTROL"])
    }

    @Test
    fun framesOlderThanTheWindowAreDroppedWithoutAck() {
        val r = Receiver(codec)
        r.start(data(5_000, 1, "new"))
        r.pollAck("l", 400)
        assertEquals(Receiver.Result.Dropped("TOO_OLD"), r.receive("l", data(10, 2, "ancient"), 200))
        assertNull(r.pollAck("l", 1_000), "no ACK: the sender must not believe it was delivered")
    }

    @Test
    fun aNewHostGivesANewBaselineButNeverMovesUsBack() {
        val r = Receiver(codec)
        r.baseline(3, 1, 0)
        assertEquals(listOf("a"), r.receive("l", data(1, 1, "a"), 0).texts())
        r.receive("l", data(3, 3, "c"), 10) // held, waiting for 2
        assertEquals(emptyList(), r.baseline(3, 9, 20), "only the first baseline of a host counts")
        r.newHost()
        r.baseline(3, 1, 30) // this host never saw 1: we are ahead of it and stay there
        assertEquals(2, r.nextExpected(3))
        assertEquals(Receiver.Result.Duplicate, r.receive("m", data(1, 1, "a"), 40))
        r.newHost()
        r.baseline(3, 4, 50) // away while 2 was sent: skip to where the host is
        assertEquals(listOf("d"), r.receive("m", data(4, 4, "d"), 60).texts())
    }

    @Test
    fun skippedNumbersAreNotWaitedFor() {
        val r = Receiver(codec)
        r.baseline(3, 1, 0)
        r.receive("l", data(4, 4, "d"), 0)
        r.receive("l", data(6, 6, "f"), 0)
        // 1..5 will not come again. 4 is already here, so only the rest was missing.
        val (missing, out) = r.skip(3, listOf(SkipRange(1, 5)), 10)
        assertEquals(listOf(SkipRange(1, 3), SkipRange(5, 1)), missing)
        assertEquals(listOf("d", "f"), out.map { String((it as Receiver.Delivery.Data).bytes) })
        assertEquals(7, r.nextExpected(3))
        assertEquals(emptyList<SkipRange>() to emptyList(), r.skip(3, listOf(SkipRange(1, 5)), 20), "nothing left to skip")
    }

    @Test
    fun foreignFramesAreDroppedWithReason() {
        val r = Receiver(codec)
        assertEquals(Receiver.Result.Dropped("SHORT"), r.receive("l", ByteArray(5), 0))
        assertEquals(1, r.drops["SHORT"])
    }
}
