package dev.offlineengine.spike

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.ParcelUuid
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * BLE host: GATT server (PSM, Wi-Fi credentials, host info), connectable advertising of
 * the service UUID, and (when [withL2cap]) an insecure L2CAP CoC listener that accepts
 * members. Also used by the Wi-Fi host to hand out hotspot credentials.
 */
@SuppressLint("MissingPermission")
class BleHost(
    private val context: Context,
    private val node: Node,
    private val label: String,
    private val withL2cap: Boolean,
    private val events: (String, String) -> Unit,
    private val wifiCredentials: () -> String = { "" },
) : Transport {
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter = manager.adapter
    private var gattServer: BluetoothGattServer? = null
    private var l2capServer: BluetoothServerSocket? = null
    private var psm: Int = 0
    private val links = ConcurrentHashMap<String, StreamLink>()
    @Volatile private var running = false
    @Volatile private var advertising = false

    override fun start() {
        check(adapter != null && adapter.isEnabled) { "Bluetooth is off" }
        running = true
        if (withL2cap) {
            val server = adapter.listenUsingInsecureL2capChannel()
            l2capServer = server
            psm = server.psm
            events("l2cap_listening", "psm=$psm")
            thread(name = "l2cap-accept", isDaemon = true) { acceptLoop(server) }
        }
        val server = manager.openGattServer(context, gattCallback)
            ?: error("openGattServer returned null")
        gattServer = server
        val service = BluetoothGattService(Uuids.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        for (uuid in listOf(Uuids.PSM, Uuids.WIFI, Uuids.INFO)) {
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    uuid,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ,
                ),
            )
        }
        server.addService(service) // advertising starts in onServiceAdded
    }

    private fun acceptLoop(server: BluetoothServerSocket) {
        while (running) {
            val socket = try {
                server.accept()
            } catch (e: Exception) {
                if (running) events("error", "l2cap accept: ${e.message}")
                return
            }
            val id = "ble:${socket.remoteDevice.address}"
            val link = StreamLink(
                id = id,
                input = socket.inputStream,
                output = socket.outputStream,
                resource = socket,
                maxWriteBytes = socket.maxTransmitPacketSize.takeIf { it in 64..65535 } ?: StreamLink.DEFAULT_MAX_WRITE,
                writeIntervalMs = StreamLink.BLE_WRITE_INTERVAL_MS,
                onPacket = { l, bytes -> node.onReceive(l, bytes) },
                onClosed = { l, reason ->
                    links.remove(l.id)
                    node.onLinkDown(l.id)
                    events("link_closed", "${l.id} $reason")
                },
            )
            links.put(id, link)?.close("replaced")
            node.onLinkUp(link)
        }
    }

    private fun startAdvertising() {
        val advertiser = adapter.bluetoothLeAdvertiser ?: run {
            events("error", "BLE advertising not supported on this device")
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(Uuids.SERVICE))
            .build()
        advertiser.startAdvertising(settings, data, advertiseCallback)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            advertising = true
            events("advertising", "started")
        }

        override fun onStartFailure(errorCode: Int) {
            events("error", "advertising failed: $errorCode")
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (status == BluetoothGatt.GATT_SUCCESS) startAdvertising() else events("error", "addService: $status")
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            events("gatt_state", "${device.address} state=$newState status=$status")
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val value = when (characteristic.uuid) {
                Uuids.PSM -> byteArrayOf((psm ushr 8).toByte(), psm.toByte())
                Uuids.WIFI -> wifiCredentials().toByteArray()
                Uuids.INFO -> "%08x\nandroid\n%s".format(node.nodeId, label).toByteArray()
                else -> null
            }
            val server = gattServer ?: return
            if (value == null || offset > value.size) {
                server.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
            } else {
                server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value.copyOfRange(offset, value.size))
            }
        }
    }

    override fun stop() {
        running = false
        runCatching { if (advertising) adapter.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        advertising = false
        runCatching { l2capServer?.close() }
        links.values.forEach { it.close("stopped") }
        links.clear()
        runCatching { gattServer?.close() }
        gattServer = null
    }

    override fun status(): String {
        val drops = links.values.sumOf { it.drops.get() }
        val frames = links.values.sumOf { it.framesSent.get() }
        val writes = links.values.sumOf { it.writes.get() }.coerceAtLeast(1)
        return "BLE host psm=$psm adv=$advertising members=${links.size} queueDrops=$drops frames/write=%.1f".format(frames.toDouble() / writes)
    }
}
