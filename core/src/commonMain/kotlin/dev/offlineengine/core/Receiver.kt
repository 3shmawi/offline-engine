package dev.offlineengine.core

/**
 * Receive pipeline for one device (wire protocol §4, §5, §8):
 * decrypt → replay check → ACK bookkeeping (duplicates re-ACKed, not delivered) → in-order
 * delivery for channel 1 → control decoding.
 *
 * Not thread-safe: the room calls it from its single dispatch thread.
 */
public class Receiver(private val codec: FrameCodec) {
    /** One payload for the app or the room. */
    public sealed class Delivery {
        public abstract val sender: Int

        public data class ControlMsg(override val sender: Int, val message: Control) : Delivery()
        public class Data(override val sender: Int, public val appChannel: Int, public val reliable: Boolean, public val bytes: ByteArray) : Delivery()
        public class Voice(override val sender: Int, public val bytes: ByteArray) : Delivery()
    }

    public sealed class Result {
        /** A new frame: [deliveries] go up; [frame] lets the host forward the original bytes. */
        public data class Fresh(val frame: Frame, val deliveries: List<Delivery>) : Result()
        /** Already seen. If it asked for an ACK, the ACK was queued again (its first ACK was probably lost). */
        public object Duplicate : Result()
        public data class Dropped(val reason: String) : Result()
    }

    private data class WindowKey(val sender: Int, val epoch: Int)

    private val windows = HashMap<WindowKey, ReplayWindow>()
    private val ordered = HashMap<Int, InOrderBuffer>()
    private val acks = HashMap<String, AckBatcher>()

    /** Diagnostic counters: drop reason → count. */
    public val drops: MutableMap<String, Int> = HashMap()

    public fun receive(linkId: String, bytes: ByteArray, nowMs: Long): Result {
        val frame = when (val o = codec.open(bytes)) {
            is Opened.Dropped -> return drop(o.reason.name)
            is Opened.Ok -> o.frame
        }
        val window = windows.getOrPut(WindowKey(frame.sender, frame.epoch)) { ReplayWindow() }
        val ackEntry = AckEntry(frame.sender, frame.seq)

        // Channel 1 frames too far ahead are dropped BEFORE the replay window records them,
        // and without an ACK, so the sender's retransmission is still accepted later.
        var relSeq = -1
        if (frame.channel == Channels.DATA_RELIABLE) {
            if (frame.payload.size < 3) return drop("SHORT_RELIABLE")
            relSeq = Be.u16(frame.payload, 0)
            val buf = ordered.getOrPut(frame.sender) { InOrderBuffer() }
            if (buf.classify(relSeq) == InOrderBuffer.Status.TOO_FAR_AHEAD) return drop("TOO_FAR_AHEAD")
        }

        if (!window.checkAndUpdate(frame.seq)) {
            if (frame.ackRequested) batcher(linkId).add(ackEntry, nowMs)
            return Result.Duplicate
        }
        if (frame.ackRequested) batcher(linkId).add(ackEntry, nowMs)

        val deliveries: List<Delivery> = when (frame.channel) {
            Channels.CONTROL -> {
                val msg = try {
                    Control.decode(frame.payload)
                } catch (e: MalformedException) {
                    return drop("MALFORMED_CONTROL")
                }
                if (msg == null) {
                    drops.inc("UNKNOWN_CONTROL")
                    emptyList()
                } else {
                    listOf(Delivery.ControlMsg(frame.sender, msg))
                }
            }
            Channels.DATA_RELIABLE -> {
                val (status, out) = ordered.getValue(frame.sender).accept(relSeq, frame.payload)
                if (status == InOrderBuffer.Status.DUPLICATE) emptyList()
                else out.map { p -> Delivery.Data(frame.sender, p[2].toInt() and 0xFF, true, p.copyOfRange(3, p.size)) }
            }
            Channels.DATA_UNRELIABLE -> {
                if (frame.payload.isEmpty()) return drop("SHORT_UNRELIABLE")
                listOf(Delivery.Data(frame.sender, frame.payload[0].toInt() and 0xFF, false, frame.payload.copyOfRange(1, frame.payload.size)))
            }
            Channels.VOICE -> listOf(Delivery.Voice(frame.sender, frame.payload))
            else -> {
                drops.inc("UNKNOWN_CHANNEL")
                emptyList()
            }
        }
        return Result.Fresh(frame, deliveries)
    }

    /** ACK message due on [linkId], if any (call regularly, e.g. every 10 ms). */
    public fun pollAck(linkId: String, nowMs: Long): Control.Ack? = acks[linkId]?.poll(nowMs)

    /** Forget per-link state when a link closes. Replay windows are per sender and survive. */
    public fun forgetLink(linkId: String) {
        acks.remove(linkId)
    }

    private fun batcher(linkId: String) = acks.getOrPut(linkId) { AckBatcher() }

    private fun drop(reason: String): Result {
        drops.inc(reason)
        return Result.Dropped(reason)
    }

    private fun MutableMap<String, Int>.inc(k: String) {
        this[k] = (this[k] ?: 0) + 1
    }
}
