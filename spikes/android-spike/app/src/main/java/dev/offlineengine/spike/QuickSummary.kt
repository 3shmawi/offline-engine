package dev.offlineengine.spike

import kotlin.math.ceil

/**
 * Accumulates one-second snapshots into a quick-test verdict shown on screen.
 * Same rules as SpikeCore's QuickSummary on iOS. Desk targets (docs/testing.md, Step 1):
 * connected within 10 s, stays connected, echo loss < 1 %, RTT p95 < 150 ms.
 *
 * - [judgeConnectTime] is false on a host: its clock also counts the time until someone
 *   starts the other phone.
 * - Silence at the very end (up to [MAX_TAIL_S]) means the other phone finished first, so
 *   it is left out of the loss and reported. Longer silence counts as loss.
 * - The RTT p95 is taken over every packet of the run, not over the per-second p95s.
 */
class QuickSummary(private val judgeConnectTime: Boolean = true) {
    private var seconds = 0
    private var firstConnectS: Int? = null
    private var connectedSeconds = 0
    private var sent = 0L
    private var echoes = 0L
    private var lossWeighted = 0.0
    private var lossWeight = 0L
    private var tailS = 0
    private var tailLossWeighted = 0.0
    private var tailLossWeight = 0L
    private val rttHistogram = IntArray(MAX_RTT_MS + 1) // 1 ms buckets, rounded up

    @Synchronized
    fun add(snap: Snapshot, peers: Int) {
        seconds++
        if (peers > 0) {
            if (firstConnectS == null) firstConnectS = seconds
            connectedSeconds++
        }
        sent += snap.sent
        echoes += snap.echoRecv
        if (peers > 0 && snap.rxBytes == 0L) {
            tailS++
            snap.echoLossPct?.let { tailLossWeighted += it * snap.sent; tailLossWeight += snap.sent }
        } else {
            keepTail() // data came back, so that silence was a real gap
            snap.echoLossPct?.let { lossWeighted += it * snap.sent; lossWeight += snap.sent }
        }
        for (rtt in snap.rttsMs) rttHistogram[ceil(rtt).toInt().coerceIn(0, MAX_RTT_MS)]++
    }

    private fun keepTail() {
        lossWeighted += tailLossWeighted
        lossWeight += tailLossWeight
        tailS = 0
        tailLossWeighted = 0.0
        tailLossWeight = 0
    }

    private fun rttP95(): Int? {
        val total = rttHistogram.sumOf { it.toLong() }
        if (total == 0L) return null
        val rank = ceil(0.95 * total).toLong()
        var seen = 0L
        return rttHistogram.indices.first { seen += rttHistogram[it]; seen >= rank }
    }

    data class Result(val pass: Boolean, val lines: List<String>) {
        fun text() = (listOf(if (pass) "✅ PASS" else "❌ FAIL") + lines).joinToString("\n")
    }

    @Synchronized
    fun result(): Result {
        val reasons = mutableListOf<String>()
        if (tailS > MAX_TAIL_S) keepTail()
        val first = firstConnectS
        val loss = if (lossWeight > 0) lossWeighted / lossWeight else null
        val p95 = rttP95()
        val afterConnect = if (first == null) 0 else seconds - first + 1
        val connectedPct = if (afterConnect > 0) 100.0 * connectedSeconds / afterConnect else 0.0
        if (first == null) {
            reasons += "never connected — check both phones use the same test and Bluetooth/Wi-Fi is on"
        } else {
            if (judgeConnectTime && first > CONNECT_TARGET_S) reasons += "connected after $first s (target ≤ $CONNECT_TARGET_S s)"
            if (connectedPct < CONNECTED_TARGET_PCT) reasons += "connected only %.0f%% of the time".format(connectedPct)
            if (echoes == 0L) reasons += "no packets came back"
            if (loss != null && loss > LOSS_TARGET_PCT) reasons += "packet loss %.1f%% (target < 1%%)".format(loss)
            if (p95 != null && p95 > RTT_TARGET_MS) reasons += "round trip p95 %d ms (target < 150 ms)".format(p95)
        }
        val facts = listOfNotNull(
            "connected after: ${first?.let { "$it s" } ?: "—"}" +
                if (judgeConnectTime) "" else " (includes waiting for the other phone)",
            "connected: %.0f%% of the time".format(connectedPct),
            "packets sent: $sent, came back: $echoes",
            "loss: ${loss?.let { "%.2f%%".format(it) } ?: "—"}",
            "round trip p95: ${p95?.let { "$it ms" } ?: "—"}",
            if (tailS > 0) "other phone silent for the last $tailS s (not counted as loss)" else null,
        )
        return Result(reasons.isEmpty(), reasons + listOf("") + facts)
    }

    companion object {
        const val CONNECT_TARGET_S = 10
        const val CONNECTED_TARGET_PCT = 95.0
        const val LOSS_TARGET_PCT = 1.0
        const val RTT_TARGET_MS = 150
        const val MAX_RTT_MS = 5_000 // echoes later than 2 s already count as lost
        const val MAX_TAIL_S = 30
    }
}
