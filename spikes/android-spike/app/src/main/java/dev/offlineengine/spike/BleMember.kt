package dev.offlineengine.spike

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import kotlin.concurrent.thread

/**
 * BLE member: scans for the host service, connects GATT, reads host info and the PSM,
 * then opens an insecure L2CAP channel. Reconnects automatically after any failure.
 *
 * In [credentialsOnly] mode it reads the Wi-Fi credentials characteristic instead and
 * hands them to [onCredentials] (used by the Wi-Fi member).
 */
@SuppressLint("MissingPermission")
class BleMember(
    private val context: Context,
    private val node: Node,
    private val events: (String, String) -> Unit,
    private val credentialsOnly: Boolean = false,
    private val onCredentials: (String) -> Unit = {},
) : Transport {
    private val adapter = context.getSystemService(BluetoothManager::class.java).adapter
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var state = "idle"
    @Volatile private var lastRssi: Int? = null
    private var gatt: BluetoothGatt? = null
    private var link: StreamLink? = null
    private var best: ScanResult? = null
    private var scanning = false
    private var attempt = 0

    override fun start() {
        check(adapter != null && adapter.isEnabled) { "Bluetooth is off" }
        running = true
        scan()
    }

    private fun scan() {
        if (!running) return
        val scanner = adapter.bluetoothLeScanner ?: run {
            events("error", "no BLE scanner")
            retryLater()
            return
        }
        best = null
        state = "scanning"
        events("scan_start", "attempt=${++attempt}")
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(Uuids.SERVICE)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(filters, settings, scanCallback)
        scanning = true
        // Collect for 2 s, then connect to the strongest host. Keep scanning if none found.
        main.postDelayed(::pickHost, 2_000)
    }

    private fun pickHost() {
        if (!running) return
        val result = best
        if (result == null) {
            main.postDelayed(::pickHost, 1_000)
            return
        }
        stopScan()
        events("host_found", "${result.device.address} rssi=${result.rssi}")
        lastRssi = result.rssi
        connect(result.device)
    }

    private fun stopScan() {
        if (scanning) runCatching { adapter.bluetoothLeScanner?.stopScan(scanCallback) }
        scanning = false
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val current = best
            if (current == null || result.rssi > current.rssi) best = result
        }

        override fun onScanFailed(errorCode: Int) {
            events("error", "scan failed: $errorCode")
            scanning = false
            retryLater()
        }
    }

    private fun connect(device: BluetoothDevice) {
        state = "connecting"
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            events("gatt_state", "state=$newState status=$status")
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                // Shorter connection interval: lower latency, more power. Voice needs it.
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                g.discoverServices()
            } else {
                fail("gatt disconnected status=$status")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val info = g.getService(Uuids.SERVICE)?.getCharacteristic(Uuids.INFO)
            if (status != BluetoothGatt.GATT_SUCCESS || info == null) {
                fail("service discovery status=$status")
                return
            }
            g.readCharacteristic(info)
        }

        @Deprecated("Needed for API < 33")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            onRead(g, c.uuid, c.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            onRead(g, c.uuid, value, status)
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) lastRssi = rssi
        }
    }

    private fun onRead(g: BluetoothGatt, uuid: java.util.UUID, value: ByteArray, status: Int) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            fail("read $uuid status=$status")
            return
        }
        val service = g.getService(Uuids.SERVICE)
        when (uuid) {
            Uuids.INFO -> {
                events("host_info", String(value).replace('\n', '|'))
                val next = if (credentialsOnly) Uuids.WIFI else Uuids.PSM
                g.readCharacteristic(service.getCharacteristic(next))
            }
            Uuids.WIFI -> {
                state = "got credentials"
                onCredentials(String(value))
                g.disconnect()
                g.close()
                gatt = null
            }
            Uuids.PSM -> {
                if (value.size < 2) {
                    fail("bad PSM value")
                    return
                }
                val psm = ((value[0].toInt() and 0xFF) shl 8) or (value[1].toInt() and 0xFF)
                openL2cap(g.device, psm)
            }
        }
    }

    private fun openL2cap(device: BluetoothDevice, psm: Int) {
        state = "opening L2CAP psm=$psm"
        thread(name = "l2cap-connect", isDaemon = true) {
            try {
                val socket = device.createInsecureL2capChannel(psm)
                socket.connect()
                val l = StreamLink(
                    id = "ble:${device.address}",
                    input = socket.inputStream,
                    output = socket.outputStream,
                    resource = socket,
                maxWriteBytes = socket.maxTransmitPacketSize.takeIf { it in 64..65535 } ?: StreamLink.DEFAULT_MAX_WRITE,
                writeIntervalMs = StreamLink.BLE_WRITE_INTERVAL_MS,
                    onPacket = { sl, bytes -> node.onReceive(sl, bytes) },
                    onClosed = { sl, reason ->
                        node.onLinkDown(sl.id)
                        fail("link closed: $reason")
                    },
                )
                link = l
                state = "connected psm=$psm"
                events("l2cap_open", "psm=$psm maxTx=${socket.maxTransmitPacketSize}")
                node.onLinkUp(l)
            } catch (e: Exception) {
                fail("l2cap connect: ${e.message}")
            }
        }
    }

    /** Tears down the current attempt and schedules a new scan. */
    private fun fail(reason: String) {
        main.post {
            if (state == "idle") return@post
            events("member_reset", reason)
            cleanup()
            retryLater()
        }
    }

    private fun retryLater() {
        state = "waiting to retry"
        if (running) main.postDelayed(::scan, 1_000)
    }

    private fun cleanup() {
        main.removeCallbacksAndMessages(null)
        stopScan()
        link?.let { l -> link = null; l.close("cleanup") }
        gatt?.let { runCatching { it.disconnect(); it.close() } }
        gatt = null
    }

    /** Called once a second by the session. */
    fun pollRssi() {
        gatt?.readRemoteRssi()
    }

    override fun stop() {
        running = false
        main.post { cleanup(); state = "idle" }
    }

    override fun status(): String {
        val drops = link?.drops?.get() ?: 0
        return "BLE member: $state queueDrops=$drops"
    }

    override fun rssi(): Int? = lastRssi
}
