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

        when (window.checkAndUpdate(frame.seq)) {
            ReplayWindow.Result.NEW -> {}
            ReplayWindow.Result.DUPLICATE -> {
                if (frame.ackRequested) batcher(linkId).add(ackEntry, nowMs)
                return Result.Duplicate
            }
            // Too old to judge: no ACK, so the sender's give-up surfaces it (never a silent loss).
            ReplayWindow.Result.TOO_OLD -> return drop("TOO_OLD")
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
                val (status, out) = ordered.getValue(frame.sender).accept(relSeq, frame.payload, nowMs)
                if (status == InOrderBuffer.Status.DUPLICATE) emptyList() else out.map { reliableDelivery(frame.sender, it) }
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

    /** Reliable data released by ending a settle time (§5). Call regularly, e.g. every 10 ms. */
    public fun pollOrdered(nowMs: Long): List<Delivery> =
        ordered.flatMap { (sender, buf) -> buf.poll(nowMs).map { reliableDelivery(sender, it) } }

    private fun reliableDelivery(sender: Int, p: ByteArray) = Delivery.Data(sender, p[2].toInt() and 0xFF, true, p.copyOfRange(3, p.size))

    /** ACK message due on [linkId], if any (call regularly, e.g. every 10 ms). */
    public fun pollAck(linkId: String, nowMs: Long): Control.Ack? = acks[linkId]?.poll(nowMs)

    private val based = HashSet<Int>() // senders whose baseline from the current host has been applied

    /** A new host: the next baseline it gives for each sender counts (§5). */
    public fun newHost() {
        based.clear()
    }

    /**
     * Applies the host's baseline for [sender] (§5): the first relSeq that this host will pass on.
     * Only the first one per host counts. If this device is already a little ahead (it got frames
     * from another host that this host never saw), it keeps its own place.
     */
    public fun baseline(sender: Int, relSeq: Int, nowMs: Long): List<Delivery> {
        if (!based.add(sender)) return emptyList()
        val own = ordered[sender]?.nextExpected
        if (own != null && ((own - relSeq) and 0xFFFF) in 1..MAX_AHEAD) return emptyList()
        return setBaseline(sender, relSeq, nowMs)
    }

    /**
     * [ranges] of [sender] will never arrive (REL_SKIP, §5). Returns the ranges that were still
     * missing here (a host passes those on), and the data that became deliverable.
     */
    public fun skip(sender: Int, ranges: List<SkipRange>, nowMs: Long): Pair<List<SkipRange>, List<Delivery>> {
        val buf = ordered.getOrPut(sender) { InOrderBuffer() }
        val results = ranges.map { buf.skip(it, nowMs) }
        return results.flatMap { it.first } to results.flatMap { it.second }.map { reliableDelivery(sender, it) }
    }

    /** relSeqs from [sender] after the next expected one that are held here or known never to arrive. */
    public fun settledAhead(sender: Int): Set<Int> = ordered[sender]?.settledAhead() ?: emptySet()

    /**
     * Sets the expected relSeq for [sender] (§5 baselines). With [onlyIfUnknown], an existing
     * baseline is kept. Returns reliable data that became deliverable.
     */
    public fun setBaseline(sender: Int, relSeq: Int, nowMs: Long, onlyIfUnknown: Boolean = false): List<Delivery> {
        val buf = ordered.getOrPut(sender) { InOrderBuffer() }
        if (onlyIfUnknown && buf.hasBaseline) return emptyList()
        return buf.setBaseline(relSeq, nowMs).map { reliableDelivery(sender, it) }
    }

    /** The next relSeq expected from [sender], or 1 when nothing is known (a new member starts at 1). */
    public fun nextExpected(sender: Int): Int = ordered[sender]?.nextExpected ?: 1

    /** Holes skipped so far, across senders (diagnostics). */
    public val gapsSkipped: Int get() = ordered.values.sumOf { it.skipped }

    /** Forget per-link state when a link closes. Replay windows are per sender and survive. */
    public fun forgetLink(linkId: String) {
        acks.remove(linkId)
    }

    private companion object {
        /** More than one link can have outstanding (§8: 64 in flight + 1024 queued). */
        const val MAX_AHEAD = 2_048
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
