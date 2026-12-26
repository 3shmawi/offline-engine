package dev.offlineengine.spike

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.io.File
import java.security.SecureRandom
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Activity visibility, set by MainActivity (used for the app_state column). */
object AppVisibility {
    @Volatile var visible = false
}

/** One test run: transport + probe node + timers + CSV logs. */
class Session(
    private val context: Context,
    val config: SpikeConfig,
    /** Called once when [SpikeConfig.durationS] has elapsed. */
    private val onFinished: () -> Unit = {},
) {
    private fun nowMicros() = SystemClock.elapsedRealtimeNanos() / 1_000

    val nodeId = SecureRandom().nextInt()
    private val startMicros = nowMicros()
    val logDir = File(
        context.getExternalFilesDir("logs"),
        "${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}-${config.transport}-${config.role}-${config.label}"
            .replace(Regex("[^A-Za-z0-9._-]"), "_"),
    )
    private val logger = CsvLogger(logDir, startMicros, withArrivals = config.range, ::nowMicros)
    private val metrics = Metrics()
    private val range = if (config.range) {
        RangeTest(if (config.transport == TransportKind.WIFI) RangeTest.WIFI_COPIES else RangeTest.BLE_COPIES)
    } else {
        null
    }
    val node = Node(nodeId, config.role, metrics, ::nowMicros, events = ::event,
        onArrival = range?.let { r ->
            { origin, seq, sent, arrival ->
                logger.arrival(origin, seq, sent, arrival)
                r.arrival(origin, seq, sent, arrival)
            }
        }).apply {
        packetSize = config.packetSize
        sending = config.sending
    }
    private val transport: Transport = when (config.transport to config.role) {
        TransportKind.BLE to Role.HOST -> BleHost(context, node, config.label, withL2cap = true, events = ::event)
        TransportKind.BLE to Role.MEMBER -> BleMember(context, node, ::event)
        TransportKind.WIFI to Role.HOST -> WifiHost(context, node, config.label, ::event)
        else -> WifiMember(context, node, config.manualWifi, ::event)
    }
    private val headset = if (config.headsetLoad) HeadsetLoad(context, ::event) else null
    private var scheduler: ScheduledExecutorService? = null
    private var lastAppState = ""
    private var elapsedS = 0
    private var finished = false
    val summary = QuickSummary(judgeConnectTime = config.role == Role.MEMBER)
    private val tone = range?.let { runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 100) }.getOrNull() }

    /** Verdict text once a quick test or range test has finished, else null. */
    @Volatile var result: String? = null
        private set

    @Volatile var lastLine: String = "starting"
        private set

    fun event(name: String, detail: String) {
        logger.event(name, detail)
    }

    fun start() {
        event("start", "node=%08x %s %s pkt=%d rate=%d sending=%s headset=%s device=%s android=%d".format(
            nodeId, config.transport, config.role, config.packetSize, config.rateHz, config.sending,
            config.headsetLoad, Build.MODEL, Build.VERSION.SDK_INT,
        ))
        headset?.let { h -> runCatching { h.start() }.onFailure { event("error", "headset load: ${it.message}") } }
        transport.start()
        val s = Executors.newScheduledThreadPool(2)
        scheduler = s
        val periodMicros = 1_000_000L / config.rateHz.coerceIn(1, 200)
        s.scheduleAtFixedRate({ runCatching { node.tick() } }, periodMicros, periodMicros, TimeUnit.MICROSECONDS)
        s.scheduleAtFixedRate({ runCatching { everySecond() }.onFailure { event("error", "metrics: ${it.message}") } },
            1, 1, TimeUnit.SECONDS)
    }

    private fun everySecond() {
        (transport as? BleMember)?.pollRssi()
        val state = appState()
        if (state != lastAppState) {
            event("app_state", state)
            lastAppState = state
        }
        val snap = metrics.snapshot(nowMicros())
        summary.add(snap, node.peerCount)
        val rssi = transport.rssi()
        // The beep tells the riders to move; the alarm stream is heard from a pocket and in silent mode.
        if (range?.add(snap, node.peerCount, rssi, nowMicros() / 1e6) == true) {
            tone?.startTone(ToneGenerator.TONE_DTMF_D, 1_500)
            event("range", range.status.replace("\n", " | "))
        }
        elapsedS++
        val battery = context.getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        logger.metric(listOf(
            "android", "${Build.MANUFACTURER} ${Build.MODEL}", config.transport.name.lowercase(),
            config.role.name.lowercase(), state, node.peerCount,
            snap.sent, snap.echoRecv, snap.rttP50Ms, snap.rttP95Ms, snap.rttMaxMs, snap.echoLossPct,
            snap.fwdRecv, snap.fwdLossPct, snap.fwdJitterMs, snap.rxBytes, snap.txBytes,
            rssi, battery, if (headset != null) 1 else 0, range?.stop ?: "",
        ))
        lastLine = buildString {
            range?.let { appendLine(it.status + "\n") }
            appendLine(transport.status())
            appendLine("node %08x  peers %d  state %s  battery %d%%".format(nodeId, node.peerCount, state, battery))
            appendLine("sent %d/s  echoes %d/s  rtt p50 %s p95 %s ms".format(snap.sent, snap.echoRecv, f(snap.rttP50Ms), f(snap.rttP95Ms)))
            appendLine("echo loss %s%%  fwd %d/s loss %s%% jitter %s ms".format(f(snap.echoLossPct), snap.fwdRecv, f(snap.fwdLossPct), f(snap.fwdJitterMs)))
            appendLine("rx %d B/s  tx %d B/s  rssi %s".format(snap.rxBytes, snap.txBytes, rssi?.toString() ?: "-"))
            headset?.let { appendLine("headset route: ${it.currentRoute()}") }
            append("logs: ${logDir.name}")
            if (config.durationS > 0) append("\n\ntime left: ${(config.durationS - elapsedS).coerceAtLeast(0)} s")
        }
        if (finished) return
        val text = when {
            range?.finished == true -> range.result()
            config.durationS > 0 && elapsedS >= config.durationS -> summary.result().text()
            else -> return
        }
        finished = true
        result = text
        event(if (range != null) "range_result" else "quick_result", text.replace("\n", " | "))
        onFinished()
    }

    private fun f(v: Double?) = v?.let { "%.1f".format(it) } ?: "-"

    private fun appState(): String {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return when {
            !power.isInteractive || keyguard.isKeyguardLocked -> "locked"
            AppVisibility.visible -> "foreground"
            else -> "background"
        }
    }

    fun stop() {
        scheduler?.shutdownNow()
        runCatching { transport.stop() }
        runCatching { headset?.stop() }
        tone?.let { Handler(Looper.getMainLooper()).postDelayed(it::release, 2_000) } // after the last beep
        event("stop", "")
        logger.close()
    }
}
