package dev.offlineengine.spike

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** One UDP peer. UDP sends are fast and non-blocking enough to call from any thread. */
class UdpLink(override val id: String, private val socket: DatagramSocket, val address: SocketAddress) : Link {
    @Volatile var lastSeenMs: Long = System.currentTimeMillis()

    override fun send(packet: ByteArray) {
        socket.send(DatagramPacket(packet, packet.size, address))
    }
}

/** Parsed "ssid\npassphrase\nhostIp\nsecurity" (PROTOCOL.md → Wi-Fi credentials). */
data class WifiCredentials(val ssid: String, val passphrase: String, val hostIp: String, val security: String = "wpa2") {
    fun encode() = listOf(ssid, passphrase, hostIp, security).joinToString("\n")

    companion object {
        fun parse(text: String): WifiCredentials? {
            val parts = text.trim().split("\n").map { it.trim() }
            if (parts.size < 3 || parts[0].isEmpty() || parts[2].isEmpty()) return null
            return WifiCredentials(parts[0], parts[1], parts[2], parts.getOrElse(3) { "wpa2" }.ifEmpty { "wpa2" })
        }
    }
}

/**
 * Wi-Fi host: starts an Android local-only hotspot, publishes its credentials over BLE
 * GATT (no L2CAP), and serves probe traffic over UDP port [UDP_PORT].
 */
@SuppressLint("MissingPermission")
class WifiHost(
    private val context: Context,
    private val node: Node,
    private val label: String,
    private val events: (String, String) -> Unit,
) : Transport {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    @Volatile private var credentials: WifiCredentials? = null
    private var socket: DatagramSocket? = null
    private val peers = ConcurrentHashMap<String, UdpLink>()
    private var ble: BleHost? = null
    @Volatile private var running = false
    @Volatile private var state = "idle"

    override fun start() {
        running = true
        state = "starting hotspot"
        val udp = DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(UDP_PORT))
        }
        socket = udp
        thread(name = "udp-host-rx", isDaemon = true) { receiveLoop(udp) }
        thread(name = "udp-host-sweep", isDaemon = true) { sweepLoop() }
        wifi.startLocalOnlyHotspot(hotspotCallback, Handler(Looper.getMainLooper()))
    }

    private val hotspotCallback = object : WifiManager.LocalOnlyHotspotCallback() {
        override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
            reservation = r
            val (ssid, pass, security) = describe(r)
            // The hotspot interface needs a moment to get its address.
            Handler(Looper.getMainLooper()).postDelayed({
                val ip = hotspotAddress() ?: "unknown"
                val creds = WifiCredentials(ssid, pass, ip, security)
                credentials = creds
                state = "hotspot up ssid=$ssid ip=$ip"
                events("hotspot_started", "ssid=$ssid ip=$ip security=$security ${channel(r)} candidates=${candidateAddresses()}")
                val host = BleHost(context, node, label, withL2cap = false, events = events, wifiCredentials = { creds.encode() })
                ble = host
                runCatching { host.start() }.onFailure { events("error", "BLE credential server: ${it.message}") }
            }, 1_500)
        }

        override fun onStopped() {
            state = "hotspot stopped"
            events("hotspot_stopped", "")
        }

        override fun onFailed(reason: Int) {
            state = "hotspot failed ($reason)"
            events("error", "local-only hotspot failed: $reason")
        }
    }

    private fun describe(r: WifiManager.LocalOnlyHotspotReservation): Triple<String, String, String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val c = r.softApConfiguration
            @Suppress("DEPRECATION")
            val ssid = c.ssid ?: ""
            val security = if (c.securityType == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE) "wpa3" else "wpa2"
            Triple(ssid.removeSurrounding("\""), c.passphrase ?: "", security)
        } else {
            @Suppress("DEPRECATION")
            val c = r.wifiConfiguration
            @Suppress("DEPRECATION")
            Triple(c?.SSID?.removeSurrounding("\"") ?: "", c?.preSharedKey?.removeSurrounding("\"") ?: "", "wpa2")
        }
    }

    /** The hotspot's band: readable by apps from Android 16 only, and then only if the system fixed it. */
    private fun channel(r: WifiManager.LocalOnlyHotspotReservation): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return "band=unknown"
        val channels = r.softApConfiguration.channels
        return "band=" + (0 until channels.size()).joinToString("+") { i ->
            val name = when (channels.keyAt(i)) {
                SoftApConfiguration.BAND_2GHZ -> "2.4GHz"
                SoftApConfiguration.BAND_5GHZ -> "5GHz"
                SoftApConfiguration.BAND_6GHZ -> "6GHz"
                else -> "mask${channels.keyAt(i)}" // several bands allowed: the system picks one
            }
            "$name/ch${channels.valueAt(i)}" // channel 0 = picked by the system
        }
    }

    /** IPv4 addresses of all up interfaces, minus those of the default (station/cellular) network. */
    private fun candidateAddresses(): List<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val exclude = cm.getLinkProperties(cm.activeNetwork)?.linkAddresses
            ?.map { it.address.hostAddress }?.toSet() ?: emptySet()
        return NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nif -> nif.inetAddresses.toList().filterIsInstance<Inet4Address>().map { nif.name to it } }
            .filter { (_, a) -> a.isSiteLocalAddress && a.hostAddress !in exclude }
            .sortedBy { (name, _) -> if (HOTSPOT_IFACE.any { name.startsWith(it) }) 0 else 1 }
            .map { (name, a) -> "$name=${a.hostAddress}" }
    }

    private fun hotspotAddress(): String? = candidateAddresses().firstOrNull()?.substringAfter('=')

    private fun receiveLoop(udp: DatagramSocket) {
        val buf = ByteArray(2048)
        while (running) {
            val dp = DatagramPacket(buf, buf.size)
            try {
                udp.receive(dp)
            } catch (e: Exception) {
                if (running) events("error", "udp receive: ${e.message}")
                return
            }
            val key = "udp:${dp.socketAddress}"
            var link = peers[key]
            if (link == null) {
                link = UdpLink(key, udp, dp.socketAddress)
                peers[key] = link
                node.onLinkUp(link, sendHello = false) // the member's HELLO gets answered by the node
            }
            link.lastSeenMs = System.currentTimeMillis()
            node.onReceive(link, buf, dp.length)
        }
    }

    private fun sweepLoop() {
        while (running) {
            Thread.sleep(1_000)
            val now = System.currentTimeMillis()
            for ((key, link) in peers) {
                if (now - link.lastSeenMs > PEER_TIMEOUT_MS) {
                    peers.remove(key)
                    node.onLinkDown(key)
                }
            }
        }
    }

    override fun stop() {
        running = false
        ble?.stop()
        runCatching { reservation?.close() }
        runCatching { socket?.close() }
        peers.clear()
        state = "idle"
    }

    override fun status(): String {
        val c = credentials
        val creds = if (c == null) "" else "\nSSID ${c.ssid}\nPASS ${c.passphrase}\nIP ${c.hostIp} (${c.security})"
        return "Wi-Fi host: $state members=${peers.size}$creds"
    }

    companion object {
        const val PEER_TIMEOUT_MS = 5_000L
        private val HOTSPOT_IFACE = listOf("swlan", "ap", "softap", "wlan1", "wlan2")
    }
}

/**
 * Wi-Fi member: gets credentials (manual text or BLE GATT from the host), joins the
 * hotspot with WifiNetworkSpecifier (the system shows an approval dialog), binds a UDP
 * socket to that network and exchanges probe traffic with the host.
 */
class WifiMember(
    private val context: Context,
    private val node: Node,
    private val manual: String,
    private val events: (String, String) -> Unit,
) : Transport {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private var ble: BleMember? = null
    @Volatile private var network: Network? = null
    private var frequency = 0
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var link: UdpLink? = null
    @Volatile private var running = false
    @Volatile private var state = "idle"
    @Volatile private var lastRxMs = 0L

    override fun start() {
        running = true
        val creds = WifiCredentials.parse(manual)
        if (creds != null) {
            join(creds)
        } else {
            state = "reading credentials over BLE"
            val b = BleMember(context, node, events, credentialsOnly = true, onCredentials = { text ->
                val parsed = WifiCredentials.parse(text)
                if (parsed == null) events("error", "bad credentials from host: '$text'") else join(parsed)
                ble?.stop()
            })
            ble = b
            b.start()
        }
        thread(name = "udp-member-hello", isDaemon = true) { helloLoop() }
    }

    private fun join(c: WifiCredentials) {
        state = "joining ${c.ssid}"
        events("wifi_join", "ssid=${c.ssid} host=${c.hostIp} security=${c.security}")
        val spec = WifiNetworkSpecifier.Builder().setSsid(c.ssid).apply {
            if (c.security == "wpa3") setWpa3Passphrase(c.passphrase) else setWpa2Passphrase(c.passphrase)
        }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                events("wifi_available", network.toString())
                this@WifiMember.network = network
                attach(network, c)
            }

            override fun onLost(network: Network) {
                events("wifi_lost", network.toString())
                this@WifiMember.network = null
                detach("network lost")
                state = "network lost, waiting"
            }

            override fun onUnavailable() {
                events("error", "wifi request unavailable (declined or not found)")
                state = "join failed"
            }
        }
        callback = cb
        cm.requestNetwork(request, cb)
    }

    private fun attach(network: Network, c: WifiCredentials) {
        detach("reattach")
        val udp = DatagramSocket()
        network.bindSocket(udp)
        socket = udp
        val l = UdpLink("udp:host", udp, InetSocketAddress(c.hostIp, UDP_PORT))
        link = l
        state = "on ${c.ssid}, talking to ${c.hostIp}"
        node.onLinkUp(l, sendHello = true)
        thread(name = "udp-member-rx", isDaemon = true) {
            val buf = ByteArray(2048)
            while (running && socket === udp) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    udp.receive(dp)
                } catch (e: Exception) {
                    break
                }
                lastRxMs = System.currentTimeMillis()
                node.onReceive(l, buf, dp.length)
            }
        }
    }

    private fun detach(reason: String) {
        val l = link ?: return
        link = null
        node.onLinkDown(l.id)
        runCatching { socket?.close() }
        socket = null
        events("udp_detached", reason)
    }

    /** HELLO every second until the host answers, and whenever the host goes quiet. */
    private fun helloLoop() {
        while (running) {
            Thread.sleep(1_000)
            val l = link ?: continue
            val quiet = System.currentTimeMillis() - lastRxMs > 3_000
            if (node.hostId == null || quiet) {
                runCatching { l.send(Packet(Packet.HELLO, node.nodeId, 0, 0).encode()) }
            }
        }
    }

    override fun stop() {
        running = false
        ble?.stop()
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        detach("stopped")
        state = "idle"
    }

    override fun status(): String = "Wi-Fi member: $state host=${node.hostId?.let { "%08x".format(it) } ?: "?"}" +
        if (frequency > 0) " ${frequency}MHz" else ""

    /** Signal of the host's hotspot. Only a joining Android phone can read it: not the host, not an iPhone. */
    override fun rssi(): Int? {
        val n = network ?: return null
        @Suppress("DEPRECATION") // the replacement carries no WifiInfo before Android 12
        val info = cm.getNetworkCapabilities(n)?.transportInfo as? WifiInfo
            ?: if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) wifi.connectionInfo else null
        if (info == null) return null
        if (info.frequency > 0 && info.frequency != frequency) {
            frequency = info.frequency
            events("wifi_channel", "frequency=${frequency}MHz")
        }
        return info.rssi.takeIf { it > NO_SIGNAL_DBM }
    }

    private companion object {
        const val NO_SIGNAL_DBM = -127 // what WifiInfo reports when it knows nothing
    }
}
