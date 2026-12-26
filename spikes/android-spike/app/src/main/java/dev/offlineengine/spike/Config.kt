package dev.offlineengine.spike

import java.util.UUID

enum class TransportKind { BLE, WIFI }

data class SpikeConfig(
    val transport: TransportKind,
    val role: Role,
    val label: String,
    val packetSize: Int = 70,
    val rateHz: Int = 50,
    val sending: Boolean = true,
    val headsetLoad: Boolean = false,
    /** Optional manual Wi-Fi credentials for members: "ssid\npassphrase\nhostIp[\nwpa2|wpa3]". */
    val manualWifi: String = "",
    /** Stop automatically after this many seconds (0 = run until Stop). */
    val durationS: Int = 0,
    /** Quick test: show a PASS/FAIL verdict when the run ends. */
    val quick: Boolean = false,
    /** Range test: the guided walk of [RangeTest]; also logs every received packet. */
    val range: Boolean = false,
)

object Uuids {
    val SERVICE: UUID = UUID.fromString("6f450001-8e2a-4b1c-9d6e-0a1b2c3d4e5f")
    val PSM: UUID = UUID.fromString("6f450002-8e2a-4b1c-9d6e-0a1b2c3d4e5f")
    val WIFI: UUID = UUID.fromString("6f450003-8e2a-4b1c-9d6e-0a1b2c3d4e5f")
    val INFO: UUID = UUID.fromString("6f450004-8e2a-4b1c-9d6e-0a1b2c3d4e5f")
}

const val UDP_PORT = 47000

/** A running transport. */
interface Transport {
    fun start()
    fun stop()

    /** One-line human-readable state for the UI. */
    fun status(): String

    /** Latest RSSI of the link to the host (members) or null. */
    fun rssi(): Int? = null
}
