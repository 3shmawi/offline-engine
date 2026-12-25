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
 * the rest wait in a backlog. Retransmits with exponential backoff capped at [maxBackoffMs],
 * and abandons a frame [giveUpMs] after its first send. Keys are (origin sender, seq),
 * because the host forwards frames it did not originate. Not thread-safe: owned by the
 * link's session.
 */
public class RetransmitQueue(
    private val window: Int = 64,
    private val maxBackoffMs: Long = 2_000,
    private val giveUpMs: Long = 10_000,
    private val maxBacklog: Int = 1024,
) {
    public data class Key(val sender: Int, val seq: Long)

    private class Pending(val key: Key, val bytes: ByteArray, val firstMs: Long, var nextAtMs: Long, var rtoMs: Long)

    private val inFlight = LinkedHashMap<Key, Pending>()
    private val backlog = ArrayDeque<Pair<Key, ByteArray>>()

    public val inFlightCount: Int get() = inFlight.size
    public val backlogCount: Int get() = backlog.size
    public val isEmpty: Boolean get() = inFlight.isEmpty() && backlog.isEmpty()

    /** Result of [poll]: frames to put on the link now, and frames abandoned. */
    public data class Poll(val send: List<ByteArray>, val abandoned: List<Key>)

    /**
     * Queues a reliable frame. Returns the bytes to transmit now, or null if the window is
     * full (it will come out of a later [poll]). Throws when the backlog overflows.
     */
    public fun offer(key: Key, bytes: ByteArray, nowMs: Long, rtoMs: Long): ByteArray? {
        if (inFlight.containsKey(key) || backlog.any { it.first == key }) return null
        if (inFlight.size < window && backlog.isEmpty()) {
            inFlight[key] = Pending(key, bytes, nowMs, nowMs + rtoMs, rtoMs)
            return bytes
        }
        check(backlog.size < maxBacklog) { "reliable backlog overflow on this link" }
        backlog.addLast(key to bytes)
        return null
    }

    /** Returns true if [key] was in flight (first ACK); false for unknown/duplicate ACKs. */
    public fun ack(key: Key): Boolean = inFlight.remove(key) != null

    /** Retransmits what is due, abandons what ran out of time, and admits backlog into the window. */
    public fun poll(nowMs: Long, rtoMs: Long): Poll {
        val send = ArrayList<ByteArray>()
        val abandoned = ArrayList<Key>()
        val it = inFlight.values.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (p.nextAtMs > nowMs) continue
            if (nowMs - p.firstMs >= giveUpMs) {
                abandoned += p.key
                it.remove()
                continue
            }
            p.rtoMs = minOf(p.rtoMs * 2, maxBackoffMs)
            p.nextAtMs = nowMs + p.rtoMs
            send += p.bytes
        }
        while (inFlight.size < window && backlog.isNotEmpty()) {
            val (key, bytes) = backlog.removeFirst()
            inFlight[key] = Pending(key, bytes, nowMs, nowMs + rtoMs, rtoMs)
            send += bytes
        }
        return Poll(send, abandoned)
    }

    /** Removes and returns everything not yet ACKed, oldest first (to carry over to a new link, §6.2). */
    public fun drain(): List<Pair<Key, ByteArray>> {
        val out = inFlight.values.map { it.key to it.bytes } + backlog
        inFlight.clear()
        backlog.clear()
        return out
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
 * In-order delivery for one sender on channel 1 (wire protocol §5): u16 relSeq, wrapping;
 * buffers up to [capacity] frames ahead (256 = 4× the per-link in-flight window).
 *
 * With no baseline yet (the receiver just joined, or this sender is new), frames are held
 * for [settleMs] after the first one arrives; then the lowest held relSeq becomes the
 * baseline. That survives reordering at the start of a stream.
 */
public class InOrderBuffer(
    private val capacity: Int = 256,
    private val settleMs: Long = 300,
    /** Longer than RetransmitQueue's 10 s give-up: never skip a frame that can still arrive (§5). */
    private val gapSkipMs: Long = 11_000,
) {
    private var expected = -1 // no baseline yet
    private var settleUntilMs = Long.MAX_VALUE
    private var reference = -1 // first relSeq seen while settling, to order the others around it
    private var gapSinceMs = -1L // when the current hole (expected missing, later ones held or skipped) appeared
    private val held = HashMap<Int, ByteArray>()
    private val voids = ArrayList<SkipRange>() // relSeqs that will never arrive (REL_SKIP)

    /** relSeqs after [nextExpected] that this buffer no longer waits for: held here, or known never to arrive. */
    public fun settledAhead(): Set<Int> = held.keys + voids.flatMap { r -> (0 until r.count).map { (r.first + it) and 0xFFFF } }
        .filter { expected < 0 || ((it - expected) and 0xFFFF) < 0x8000 }

    /** Number of holes skipped (§5 gap skip). */
    public var skipped: Int = 0
        private set

    /** Next relSeq this buffer will deliver, or null with no baseline. */
    public val nextExpected: Int? get() = if (expected >= 0) expected else null

    /** Sets the baseline from the roster (§5). Held frames older than it are discarded. */
    public fun setBaseline(relSeq: Int, nowMs: Long): List<ByteArray> {
        expected = relSeq and 0xFFFF
        held.keys.removeAll { ((it - expected) and 0xFFFF) >= 0x8000 }
        gapSinceMs = -1
        return drainRun(nowMs)
    }

    /**
     * The relSeqs in [r] will never arrive (§5): stop waiting for them. Frames already held are
     * still delivered. Returns the ranges that really were missing, and what became deliverable.
     */
    public fun skip(r: SkipRange, nowMs: Long): Pair<List<SkipRange>, List<ByteArray>> {
        val missing = (0 until r.count).map { (r.first + it) and 0xFFFF }
            .filter { !held.containsKey(it) && (expected < 0 || ((it - expected) and 0xFFFF) < 0x8000) }
        if (missing.isEmpty()) return emptyList<SkipRange>() to emptyList()
        voids += r
        return ranges(missing) to if (expected < 0) emptyList() else drainRun(nowMs)
    }

    public enum class Status { DELIVERED_OR_HELD, DUPLICATE, TOO_FAR_AHEAD }

    public val hasBaseline: Boolean get() = expected >= 0

    /** What [accept] would return for [relSeq], without changing anything. */
    public fun classify(relSeq: Int): Status {
        if (expected < 0) {
            return when {
                held.containsKey(relSeq) -> Status.DUPLICATE
                held.size >= capacity -> Status.TOO_FAR_AHEAD
                else -> Status.DELIVERED_OR_HELD
            }
        }
        val diff = (relSeq - expected) and 0xFFFF
        return when {
            diff >= 0x8000 || held.containsKey(relSeq) -> Status.DUPLICATE
            diff >= capacity -> Status.TOO_FAR_AHEAD
            else -> Status.DELIVERED_OR_HELD
        }
    }

    /** Accepts one frame; returns the status and the payloads now deliverable, in order. */
    public fun accept(relSeq: Int, payload: ByteArray, nowMs: Long): Pair<Status, List<ByteArray>> {
        val status = classify(relSeq)
        if (status != Status.DELIVERED_OR_HELD) return status to emptyList()
        held[relSeq] = payload
        if (expected < 0) {
            if (reference < 0) {
                reference = relSeq
                settleUntilMs = nowMs + settleMs
            }
            return status to poll(nowMs)
        }
        return status to drainRun(nowMs)
    }

    /** Ends a settle time or skips a stale hole when due; returns what became deliverable. Call regularly. */
    public fun poll(nowMs: Long): List<ByteArray> {
        if (expected < 0) {
            if (held.isEmpty() || nowMs < settleUntilMs) return emptyList()
            // Lowest relSeq held, comparing around the first one seen (handles wraparound).
            expected = held.keys.minBy { k -> ((k - reference + 0x8000) and 0xFFFF) }
            return drainRun(nowMs)
        }
        if (gapSinceMs >= 0 && nowMs - gapSinceMs >= gapSkipMs) {
            expected = (held.keys + voids.map { it.first }).minBy { k -> ((k - expected) and 0xFFFF) }
            skipped++
            gapSinceMs = -1
            return drainRun(nowMs)
        }
        return emptyList()
    }

    private fun drainRun(nowMs: Long): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        val before = expected
        for (i in 0 until 0x8000) { // bounded: wrong skip ranges could cover every relSeq
            val next = held.remove(expected)
            if (next != null) out += next else if (voids.none { ((expected - it.first) and 0xFFFF) < it.count }) break
            expected = (expected + 1) and 0xFFFF
        }
        voids.removeAll { ((expected - it.first) and 0xFFFF).let { d -> d >= it.count && d < 0x8000 } }
        gapSinceMs = when {
            held.isEmpty() && voids.isEmpty() -> -1
            gapSinceMs < 0 || expected != before -> nowMs
            else -> gapSinceMs
        }
        return out
    }
}

/** Packs consecutive relSeqs (modulo 2^16, in order) into ranges, short enough to compare modulo 2^16. */
internal fun ranges(relSeqs: List<Int>): List<SkipRange> {
    val out = ArrayList<SkipRange>()
    for (r in relSeqs) {
        val last = out.lastOrNull()
        if (last != null && last.count < Control.MAX_SKIP_COUNT && (last.first + last.count) and 0xFFFF == r) out[out.lastIndex] = last.copy(count = last.count + 1)
        else out += SkipRange(r, 1)
    }
    return out
}
