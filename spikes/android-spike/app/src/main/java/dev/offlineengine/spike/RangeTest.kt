package dev.offlineengine.spike

import kotlin.math.ceil

/** One stop of the walk: how far apart the riders are, and where both carry the phone. */
data class RangeStop(val distanceM: Int, val place: String) {
    val label = "$distanceM m $place"
}

/** Round trips in 1 ms buckets, rounded up, so a percentile covers every packet of a run. */
class RttHistogram {
    private val buckets = IntArray(MAX_MS + 1)

    fun add(rttsMs: List<Double>) {
        for (rtt in rttsMs) buckets[ceil(rtt).toInt().coerceIn(0, MAX_MS)]++
    }

    fun p95(): Int? {
        val total = buckets.sumOf { it.toLong() }
        if (total == 0L) return null
        val rank = ceil(0.95 * total).toLong()
        var seen = 0L
        return buckets.indices.first { seen += buckets[it]; seen >= rank }
    }

    companion object {
        const val MAX_MS = 5_000 // echoes later than 2 s already count as lost
    }
}

/**
 * The guided range walk (docs/testing.md → Range test). Same rules as SpikeCore's RangeTest.
 *
 * Each phone starts its own clock when data first arrives from the other one, so both follow
 * the same timetable without talking about it. A stop is [MOVE_S] to walk there, then
 * [MEASURE_S] of measuring; the rest of [STOP_S] absorbs the difference between the two clocks.
 *
 * The verdict is the voice this phone would not have heard ([voiceLostPct]), not the packets
 * lost: the voice code repairs most single losses on Wi-Fi with backup copies. The other phone
 * shows the other direction.
 */
class RangeTest(private val copies: Int) {
    private class Arrival(val origin: Int, val seq: Int, val sentMicros: Long, val arrivalMicros: Long)

    private class Sum {
        val arrivals = ArrayList<Arrival>()
        val rtts = RttHistogram()
        val rssi = ArrayList<Int>()
    }

    private val sums = STOPS.map { Sum() }
    private var firstS: Double? = null // when the test began waiting
    private var startS: Double? = null // when data first arrived
    private var lastIndex = -1

    var finished = false
        private set

    /** Label of the stop being measured, or "" while walking or waiting (the `stop` CSV column). */
    var stop = ""
        private set

    /** What to do now, for the screen. */
    var status = "Waiting for the other phone…"
        private set

    /** One packet from the other phone, both times in µs ([arrivalMicros] on the clock of [add]). */
    @Synchronized
    fun arrival(origin: Int, seq: Int, sentMicros: Long, arrivalMicros: Long) {
        val t = arrivalMicros / 1e6 - (startS ?: return)
        val index = (t / STOP_S).toInt()
        if (index !in STOPS.indices) return
        val phase = t - index * STOP_S - (MOVE_S - 1)
        if (phase >= 0 && phase < MEASURE_S + WAIT_MICROS / 1e6) sums[index].arrivals += Arrival(origin, seq, sentMicros, arrivalMicros)
    }

    /**
     * Share of the other phone's 20 ms voice frames that could not be played on time. A probe
     * packet stands for a voice packet with one new frame and [copies] older ones. The fastest
     * packet sets the delay; a frame is played when it, or a copy of it, arrives at most
     * [WAIT_MICROS] after that. Frames never sent (no connection) count as lost.
     * tools/harness/analyze.py computes the same from the logs.
     */
    private fun voiceLostPct(index: Int): Double {
        val arrivals = sums[index].arrivals
        val fastest = arrivals.minOfOrNull { it.arrivalMicros - it.sentMicros } ?: return 100.0
        val start = ((startS!! + index * STOP_S + MOVE_S - 1) * 1e6).toLong()
        val window = start until start + MEASURE_S * 1_000_000L
        val played = HashSet<Long>()
        for (a in arrivals) for (back in 0..copies) {
            val due = a.sentMicros - back * FRAME_MICROS + fastest
            if (due in window && a.arrivalMicros - due <= WAIT_MICROS) {
                played += (a.origin.toLong() shl 32) + (a.seq.toLong() and 0xFFFFFFFFL) - back
            }
        }
        return (100.0 * (1 - played.size * FRAME_MICROS / (MEASURE_S * 1e6))).coerceAtLeast(0.0)
    }

    /** Adds one second of measurements taken at [nowS]. Returns true when it is time to beep. */
    @Synchronized
    fun add(snap: Snapshot, peers: Int, rssi: Int?, nowS: Double): Boolean {
        if (finished) return false
        val first = firstS ?: nowS.also { firstS = it }
        if (startS == null) {
            if (peers == 0 || snap.rxBytes == 0L) {
                if (nowS - first >= MAX_WAIT_S) finished = true
                return finished
            }
            startS = nowS
        }
        val t = nowS - startS!!
        val index = (t / STOP_S).toInt()
        if (index >= STOPS.size) {
            finished = true
            stop = ""
            return true
        }
        val s = STOPS[index]
        val phase = t - index * STOP_S
        if (phase >= MOVE_S && phase < MOVE_S + MEASURE_S) {
            stop = s.label
            status = "Stop ${index + 1} of ${STOPS.size}: ${s.label}\nMeasuring, %.0f s left".format(MOVE_S + MEASURE_S - phase)
            sums[index].rtts.add(snap.rttsMs)
            if (rssi != null && peers > 0) sums[index].rssi += rssi
        } else {
            stop = ""
            status = if (phase < MOVE_S) {
                "Go to stop ${index + 1} of ${STOPS.size}: ${s.label}\nMeasuring starts in %.0f s".format(MOVE_S - phase)
            } else {
                "Stop ${index + 1} of ${STOPS.size} done. Wait for the beep."
            }
        }
        val cue = index != lastIndex
        lastIndex = index
        return cue
    }

    @Synchronized
    fun result(): String {
        if (startS == null) return "❌ The phones never connected. Start side by side, with the same test on both."
        val lines = STOPS.mapIndexed { i, s ->
            val sum = sums[i]
            val lost = voiceLostPct(i)
            val p95 = sum.rtts.p95()
            val signal = sum.rssi.sorted().let { if (it.isEmpty()) "" else ", signal ${it[it.size / 2]} dBm" }
            if (p95 == null) {
                "❌ ${s.label}: nothing got through"
            } else {
                val ok = lost <= lossTargetPct(s.distanceM) && p95 <= RTT_TARGET_MS
                "${if (ok) "✅" else "❌"} ${s.label}: voice lost %.1f%%, round trip p95 $p95 ms$signal".format(lost)
            }
        }
        return (lines + "" + "Now tap Share logs on both phones.").joinToString("\n")
    }

    companion object {
        /** From easy to hard, so a lost link spoils as few stops as possible. */
        val STOPS = listOf(
            RangeStop(10, "pocket"),
            RangeStop(30, "pocket"),
            RangeStop(50, "handlebar"),
            RangeStop(50, "pocket"),
        )
        const val MOVE_S = 40
        const val MEASURE_S = 135
        const val STOP_S = 180
        const val MAX_WAIT_S = 180

        // The voice library's defaults (ov_defaults in voice/src/packet.c).
        const val WIFI_COPIES = 3
        const val BLE_COPIES = 0
        const val WAIT_MICROS = 140_000L
        const val FRAME_MICROS = 20_000L

        // Tests T5 and T13 in docs/assessment.md (round trip = twice the one-way target).
        const val RTT_TARGET_MS = 300
        fun lossTargetPct(distanceM: Int) = if (distanceM <= 10) 2.0 else 5.0
    }
}
