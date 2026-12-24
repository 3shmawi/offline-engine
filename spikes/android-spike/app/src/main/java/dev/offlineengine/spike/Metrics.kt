package dev.offlineengine.spike

import kotlin.math.abs
import kotlin.math.ceil

/** One second of measurements: one row of metrics.csv. */
data class Snapshot(
    val sent: Int,
    val echoRecv: Int,
    val rttP50Ms: Double?,
    val rttP95Ms: Double?,
    val rttMaxMs: Double?,
    val echoLossPct: Double?,
    val fwdRecv: Int,
    val fwdLossPct: Double?,
    val fwdJitterMs: Double?,
    val rxBytes: Long,
    val txBytes: Long,
    /** Every round trip of the window, ascending. Not written to the CSV. */
    val rttsMs: List<Double> = emptyList(),
)

/**
 * Collects probe statistics. Thread-safe (all methods synchronized).
 *
 * - Echo loss: a packet sent to a peer counts as lost if its ECHO has not arrived
 *   [echoTimeoutMicros] after sending. It is judged once, when it "matures".
 * - Forwarded streams: sequence gaps per origin, plus RFC 3550 interarrival jitter
 *   (independent of the clock offset between devices).
 */
class Metrics(private val echoTimeoutMicros: Long = 2_000_000) {
    private data class Key(val peer: String, val seq: Int)

    private val pending = LinkedHashMap<Key, Long>()
    private val echoed = HashSet<Key>()
    private val rtts = ArrayList<Double>()
    private var sent = 0
    private var echoRecv = 0
    private var rxBytes = 0L
    private var txBytes = 0L

    private class Stream {
        var nextSeq = -1L
        var lastTransit = 0L
        var hasTransit = false
        var jitterMicros = 0.0
        var recv = 0
        var lost = 0
    }

    private val streams = HashMap<Int, Stream>()

    @Synchronized
    fun onSent(peer: String, seq: Int, sentMicros: Long, bytes: Int) {
        sent++
        txBytes += bytes
        pending[Key(peer, seq)] = sentMicros
    }

    @Synchronized
    fun onTx(bytes: Int) {
        txBytes += bytes
    }

    @Synchronized
    fun onRx(bytes: Int) {
        rxBytes += bytes
    }

    @Synchronized
    fun onEcho(peer: String, seq: Int, sentMicros: Long, nowMicros: Long) {
        val key = Key(peer, seq)
        if (!pending.containsKey(key) || !echoed.add(key)) return // late or duplicate
        echoRecv++
        rtts += (nowMicros - sentMicros) / 1000.0
    }

    /** A DATA packet from another origin (forwarded by the host, or received by the host). */
    @Synchronized
    fun onStreamPacket(origin: Int, seq: Int, sentMicros: Long, arrivalMicros: Long) {
        val s = streams.getOrPut(origin) { Stream() }
        val seqL = seq.toLong() and 0xFFFFFFFFL
        if (s.nextSeq >= 0) {
            if (seqL < s.nextSeq) return // reordered or duplicate: ignore for loss accounting
            s.lost += (seqL - s.nextSeq).toInt()
        }
        s.nextSeq = seqL + 1
        s.recv++
        val transit = arrivalMicros - sentMicros
        if (s.hasTransit) {
            val d = abs(transit - s.lastTransit).toDouble()
            s.jitterMicros += (d - s.jitterMicros) / 16.0
        }
        s.lastTransit = transit
        s.hasTransit = true
    }

    /** Closes the current window and resets the per-window counters. */
    @Synchronized
    fun snapshot(nowMicros: Long): Snapshot {
        var matured = 0
        var lost = 0
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val (key, sentAt) = it.next()
            if (nowMicros - sentAt < echoTimeoutMicros) continue
            matured++
            if (!echoed.remove(key)) lost++
            it.remove()
        }
        val sorted = rtts.sorted()
        var fwdRecv = 0
        var fwdLost = 0
        var jitterSum = 0.0
        for (s in streams.values) {
            fwdRecv += s.recv
            fwdLost += s.lost
            jitterSum += s.jitterMicros
            s.recv = 0
            s.lost = 0
        }
        val snap = Snapshot(
            sent = sent,
            echoRecv = echoRecv,
            rttP50Ms = percentile(sorted, 0.50),
            rttP95Ms = percentile(sorted, 0.95),
            rttMaxMs = sorted.lastOrNull(),
            echoLossPct = if (matured == 0) null else 100.0 * lost / matured,
            fwdRecv = fwdRecv,
            fwdLossPct = if (fwdRecv + fwdLost == 0) null else 100.0 * fwdLost / (fwdRecv + fwdLost),
            fwdJitterMs = if (streams.isEmpty()) null else jitterSum / streams.size / 1000.0,
            rxBytes = rxBytes,
            txBytes = txBytes,
            rttsMs = sorted,
        )
        rtts.clear()
        sent = 0
        echoRecv = 0
        rxBytes = 0
        txBytes = 0
        return snap
    }

    @Synchronized
    fun forgetStream(origin: Int) {
        streams.remove(origin)
    }

    companion object {
        /** Nearest-rank percentile of an ascending list; null when empty. */
        fun percentile(sorted: List<Double>, p: Double): Double? {
            if (sorted.isEmpty()) return null
            val rank = ceil(p * sorted.size).toInt().coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }
    }
}
