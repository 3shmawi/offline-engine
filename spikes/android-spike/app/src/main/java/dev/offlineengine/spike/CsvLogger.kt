package dev.offlineengine.spike

import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.time.Instant

/** Writes metrics.csv, events.csv and, for a range test, arrivals.csv (columns: spikes/PROTOCOL.md → Metrics). */
class CsvLogger(
    val dir: File,
    private val startMicros: Long,
    withArrivals: Boolean = false,
    private val clockMicros: () -> Long,
) {
    private val metrics: FileWriter
    private val events: FileWriter
    private val arrivals: BufferedWriter?

    init {
        dir.mkdirs()
        metrics = FileWriter(File(dir, "metrics.csv"))
        events = FileWriter(File(dir, "events.csv"))
        metrics.write(METRICS_HEADER + "\n")
        events.write("ts_iso,elapsed_s,event,detail\n")
        metrics.flush()
        events.flush()
        arrivals = if (withArrivals) File(dir, "arrivals.csv").bufferedWriter() else null
        arrivals?.write("origin,seq,sent_us,arrival_us\n")
    }

    /** One received packet: [sentMicros] on the sender's clock, the arrival since this log began. */
    @Synchronized
    fun arrival(origin: Int, seq: Int, sentMicros: Long, arrivalMicros: Long) {
        arrivals?.write("%08x,${seq.toUInt()},$sentMicros,${arrivalMicros - startMicros}\n".format(origin))
    }

    private fun elapsed() = "%.3f".format(java.util.Locale.ROOT, (clockMicros() - startMicros) / 1e6)

    @Synchronized
    fun metric(fields: List<Any?>) {
        val row = listOf(Instant.now().toString(), elapsed()) + fields
        metrics.write(row.joinToString(",") { fmt(it) } + "\n")
        metrics.flush()
        arrivals?.flush()
    }

    @Synchronized
    fun event(name: String, detail: String) {
        events.write(listOf(Instant.now().toString(), elapsed(), name, detail).joinToString(",") { fmt(it) } + "\n")
        events.flush()
    }

    @Synchronized
    fun close() {
        metrics.close()
        events.close()
        arrivals?.close()
    }

    private fun fmt(v: Any?): String = when (v) {
        null -> ""
        is Double -> "%.2f".format(java.util.Locale.ROOT, v)
        is String -> if (v.any { it == ',' || it == '"' || it == '\n' }) "\"" + v.replace("\"", "\"\"").replace("\n", " ") + "\"" else v
        else -> v.toString()
    }

    companion object {
        const val METRICS_HEADER =
            "ts_iso,elapsed_s,platform,device,transport,role,app_state,peers," +
                "sent,echo_recv,rtt_p50_ms,rtt_p95_ms,rtt_max_ms,echo_loss_pct," +
                "fwd_recv,fwd_loss_pct,fwd_jitter_ms,rx_bytes,tx_bytes,rssi_dbm,battery_pct,headset_load,stop"
    }
}
