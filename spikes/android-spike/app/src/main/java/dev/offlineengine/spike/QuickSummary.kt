package dev.offlineengine.spike

/**
 * Accumulates one-second snapshots into a quick-test verdict shown on screen.
 * Same rules as SpikeCore's QuickSummary on iOS. Desk targets (docs/testing.md, Step 1):
 * connected within 10 s, stays connected, echo loss < 1 %, RTT p95 < 150 ms.
 */
class QuickSummary {
    private var seconds = 0
    private var firstConnectS: Int? = null
    private var connectedSeconds = 0
    private var sent = 0L
    private var echoes = 0L
    private var lossWeighted = 0.0
    private var lossWeight = 0L
    private val p95s = ArrayList<Double>()

    @Synchronized
    fun add(snap: Snapshot, peers: Int) {
        seconds++
        if (peers > 0) {
            if (firstConnectS == null) firstConnectS = seconds
            connectedSeconds++
        }
        sent += snap.sent
        echoes += snap.echoRecv
        snap.echoLossPct?.let { lossWeighted += it * snap.sent; lossWeight += snap.sent }
        snap.rttP95Ms?.let { p95s += it }
    }

    data class Result(val pass: Boolean, val lines: List<String>) {
        fun text() = (listOf(if (pass) "✅ PASS" else "❌ FAIL") + lines).joinToString("\n")
    }

    @Synchronized
    fun result(): Result {
        val reasons = mutableListOf<String>()
        val first = firstConnectS
        val loss = if (lossWeight > 0) lossWeighted / lossWeight else null
        val p95 = Metrics.percentile(p95s.sorted(), 0.95)
        val afterConnect = if (first == null) 0 else seconds - first + 1
        val connectedPct = if (afterConnect > 0) 100.0 * connectedSeconds / afterConnect else 0.0
        if (first == null) {
            reasons += "never connected — check both phones use the same test and Bluetooth/Wi-Fi is on"
        } else {
            if (first > CONNECT_TARGET_S) reasons += "connected after $first s (target ≤ $CONNECT_TARGET_S s)"
            if (connectedPct < CONNECTED_TARGET_PCT) reasons += "connected only %.0f%% of the time".format(connectedPct)
            if (echoes == 0L) reasons += "no packets came back"
            if (loss != null && loss > LOSS_TARGET_PCT) reasons += "packet loss %.1f%% (target < 1%%)".format(loss)
            if (p95 != null && p95 > RTT_TARGET_MS) reasons += "round trip p95 %.0f ms (target < 150 ms)".format(p95)
        }
        val facts = listOf(
            "connected after: ${first?.let { "$it s" } ?: "—"}",
            "connected: %.0f%% of the time".format(connectedPct),
            "packets sent: $sent, came back: $echoes",
            "loss: ${loss?.let { "%.2f%%".format(it) } ?: "—"}",
            "round trip p95: ${p95?.let { "%.0f ms".format(it) } ?: "—"}",
        )
        return Result(reasons.isEmpty(), reasons + listOf("") + facts)
    }

    companion object {
        const val CONNECT_TARGET_S = 10
        const val CONNECTED_TARGET_PCT = 95.0
        const val LOSS_TARGET_PCT = 1.0
        const val RTT_TARGET_MS = 150.0
    }
}
