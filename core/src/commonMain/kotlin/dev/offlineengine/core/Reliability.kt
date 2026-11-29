package dev.offlineengine.core

import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.math.abs
import kotlin.math.max

/** Per-sender frame counter (wire protocol §4): starts at 1, never reused under one key. Thread-safe. */
@OptIn(ExperimentalAtomicApi::class)
public class SeqCounter(start: Long = 1) {
    private val next = AtomicLong(start)

    public fun next(): Long {
        val v = next.fetchAndAdd(1)
        check(v <= 0xFFFFFFFFL) { "sequence space exhausted: rekey required" }
        return v
    }
}

/** Smoothed RTT (RFC 6298 style) from PING/PONG. RTO = max(100 ms, 2 × SRTT) per §8. */
public class RttEstimator(private val minRtoMs: Long = 100, private val initialRtoMs: Long = 300) {
    public var srttMs: Double? = null
        private set
    public var rttVarMs: Double = 0.0
        private set

    public fun update(sampleMs: Double) {
        val s = srttMs
        if (s == null) {
            srttMs = sampleMs
            rttVarMs = sampleMs / 2
        } else {
            rttVarMs = 0.75 * rttVarMs + 0.25 * abs(s - sampleMs)
            srttMs = 0.875 * s + 0.125 * sampleMs
        }
    }

    public val rtoMs: Long get() = srttMs?.let { max(minRtoMs, (2 * it).toLong()) } ?: initialRtoMs
}

/**
 * Reliable sending on ONE link (wire protocol §8): at most [window] unACKed frames in flight,
 * the rest wait in a backlog; retransmits with exponential backoff; gives up after
 * [maxTransmissions]. Keys are (origin sender, seq), because the host forwards frames it
 * did not originate. Not thread-safe: owned by the link's session.
 */
public class RetransmitQueue(
    private val window: Int = 64,
    private val maxTransmissions: Int = 5,
    private val maxBacklog: Int = 1024,
) {
    public data class Key(val sender: Int, val seq: Long)

    private class Pending(val key: Key, val bytes: ByteArray, var nextAtMs: Long, var rtoMs: Long, var transmissions: Int)

    private val inFlight = LinkedHashMap<Key, Pending>()
    private val backlog = ArrayDeque<Pair<Key, ByteArray>>()

    public val inFlightCount: Int get() = inFlight.size
    public val backlogCount: Int get() = backlog.size

    /** Result of [poll]: frames to put on the link now, and frames abandoned. */
    public data class Poll(val send: List<ByteArray>, val abandoned: List<Key>)

    /**
     * Queues a reliable frame. Returns the bytes to transmit now, or null if the window is
     * full (it will come out of a later [poll]). Throws when the backlog overflows.
     */
    public fun offer(key: Key, bytes: ByteArray, nowMs: Long, rtoMs: Long): ByteArray? {
        if (inFlight.size < window && backlog.isEmpty()) {
            inFlight[key] = Pending(key, bytes, nowMs + rtoMs, rtoMs, 1)
            return bytes
        }
        check(backlog.size < maxBacklog) { "reliable backlog overflow on this link" }
        backlog.addLast(key to bytes)
        return null
    }

    /** Returns true if [key] was in flight (first ACK); false for unknown/duplicate ACKs. */
    public fun ack(key: Key): Boolean = inFlight.remove(key) != null

    /** Retransmits what is due, abandons what ran out of attempts, and admits backlog into the window. */
    public fun poll(nowMs: Long, rtoMs: Long): Poll {
        val send = ArrayList<ByteArray>()
        val abandoned = ArrayList<Key>()
        val it = inFlight.values.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (p.nextAtMs > nowMs) continue
            if (p.transmissions >= maxTransmissions) {
                abandoned += p.key
                it.remove()
                continue
            }
            p.transmissions++
            p.rtoMs *= 2
            p.nextAtMs = nowMs + p.rtoMs
            send += p.bytes
        }
        while (inFlight.size < window && backlog.isNotEmpty()) {
            val (key, bytes) = backlog.removeFirst()
            inFlight[key] = Pending(key, bytes, nowMs + rtoMs, rtoMs, 1)
            send += bytes
        }
        return Poll(send, abandoned)
    }

    /** Next time [poll] has work, or null when idle. */
    public fun nextDueMs(): Long? = inFlight.values.minOfOrNull { it.nextAtMs }
}

/** Collects (sender, seq) pairs to ACK on one link; flushes after [maxDelayMs] or at 32 entries (§8). */
public class AckBatcher(private val maxDelayMs: Long = 20) {
    private val pending = ArrayList<AckEntry>()
    private var oldestMs = 0L

    public fun add(entry: AckEntry, nowMs: Long) {
        if (pending.isEmpty()) oldestMs = nowMs
        if (entry !in pending) pending += entry
    }

    /** Returns an ACK message when one is due, else null. */
    public fun poll(nowMs: Long): Control.Ack? {
        if (pending.isEmpty()) return null
        if (pending.size < Control.MAX_ACK_ENTRIES && nowMs - oldestMs < maxDelayMs) return null
        val take = pending.take(Control.MAX_ACK_ENTRIES)
        repeat(take.size) { pending.removeAt(0) }
        oldestMs = nowMs
        return Control.Ack(take)
    }

    public val size: Int get() = pending.size
}

/**
 * In-order delivery for one sender on channel 1 (wire protocol §5): u16 relSeq from 1,
 * wrapping; buffers up to [capacity] frames ahead.
 */
public class InOrderBuffer(private val capacity: Int = 64) {
    private var expected = 1
    private val held = HashMap<Int, ByteArray>()

    public enum class Status { DELIVERED_OR_HELD, DUPLICATE, TOO_FAR_AHEAD }

    /** What [accept] would return for [relSeq], without changing anything. */
    public fun classify(relSeq: Int): Status {
        val diff = (relSeq - expected) and 0xFFFF
        return when {
            diff >= 0x8000 || held.containsKey(relSeq) -> Status.DUPLICATE
            diff >= capacity -> Status.TOO_FAR_AHEAD
            else -> Status.DELIVERED_OR_HELD
        }
    }

    /** Accepts one frame; returns the status and the payloads now deliverable, in order. */
    public fun accept(relSeq: Int, payload: ByteArray): Pair<Status, List<ByteArray>> {
        val diff = (relSeq - expected) and 0xFFFF
        if (diff >= 0x8000 || held.containsKey(relSeq)) return Status.DUPLICATE to emptyList()
        if (diff >= capacity) return Status.TOO_FAR_AHEAD to emptyList()
        held[relSeq] = payload
        val out = ArrayList<ByteArray>()
        while (true) {
            val next = held.remove(expected) ?: break
            out += next
            expected = (expected + 1) and 0xFFFF
        }
        return Status.DELIVERED_OR_HELD to out
    }
}
