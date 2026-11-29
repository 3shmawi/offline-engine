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

    @Test
    fun reliableDataIsDeliveredInOrderAndAcked() {
        val r = Receiver(codec)
        assertEquals(emptyList(), r.receive("l", data(11, 2, "b"), 0).texts())
        assertEquals(listOf("a", "b"), r.receive("l", data(10, 1, "a"), 1).texts())
        assertNull(r.pollAck("l", 5), "batched for up to 20 ms")
        assertEquals(setOf(AckEntry(3, 10), AckEntry(3, 11)), r.pollAck("l", 25)!!.entries.toSet())
    }

    @Test
    fun duplicateIsReAckedButNotRedelivered() {
        val r = Receiver(codec)
        val f = data(10, 1, "a")
        assertEquals(listOf("a"), r.receive("l", f, 0).texts())
        r.pollAck("l", 100) // first ACK goes out... and is lost
        assertEquals(Receiver.Result.Duplicate, r.receive("l", f, 200))
        assertEquals(listOf(AckEntry(3, 10)), r.pollAck("l", 300)!!.entries)
    }

    @Test
    fun tooFarAheadIsNotAckedAndStillAcceptedLater() {
        val r = Receiver(codec)
        val far = data(100, 70, "late") // relSeq 70 while expecting 1: outside the 64 buffer
        assertIs<Receiver.Result.Dropped>(r.receive("l", far, 0))
        assertNull(r.pollAck("l", 1_000))
        for (rel in 1..69) r.receive("l", data(rel.toLong(), rel, "x"), 1_000)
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
    fun foreignFramesAreDroppedWithReason() {
        val r = Receiver(codec)
        assertEquals(Receiver.Result.Dropped("SHORT"), r.receive("l", ByteArray(5), 0))
        assertEquals(1, r.drops["SHORT"])
    }
}
