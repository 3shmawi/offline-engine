import Foundation
import Network
import NetworkExtension
import SpikeCore

/// One UDP peer over an NWConnection.
final class UdpLink: Link {
    let id: String
    let connection: NWConnection

    init(id: String, connection: NWConnection) {
        self.id = id
        self.connection = connection
    }

    func send(_ packet: Data) {
        connection.send(content: packet, completion: .idempotent)
    }
}

/// Wi-Fi member: gets credentials (manual text or BLE GATT from the Android host), joins
/// the hotspot with NEHotspotConfiguration (iOS asks the user once), then exchanges probe
/// traffic with the host over UDP. Needs the Hotspot Configuration entitlement and the
/// local network permission.
final class WifiMember: Transport {
    private let node: Node
    private let manual: String
    private let events: (String, String) -> Void
    private let queue = DispatchQueue(label: "oe.wifi.member")
    private var ble: BleMember?
    private var link: UdpLink?
    private var credentials: WifiCredentials?
    private var running = false
    private var state = "idle"
    private var lastRx: UInt64 = 0
    private var helloTimer: DispatchSourceTimer?

    init(node: Node, manual: String, events: @escaping (String, String) -> Void) {
        self.node = node
        self.manual = manual
        self.events = events
    }

    func start() {
        queue.async {
            self.running = true
            if let c = WifiCredentials(self.manual) {
                self.join(c)
            } else {
                self.state = "reading credentials over BLE"
                let b = BleMember(node: self.node, events: self.events, credentialsOnly: true) { [weak self] text in
                    guard let self else { return }
                    self.queue.async {
                        self.ble?.stop()
                        self.ble = nil
                        if let c = WifiCredentials(text) {
                            self.join(c)
                        } else {
                            self.state = "bad credentials from host"
                            self.events("error", "bad credentials: '\(text)'")
                        }
                    }
                }
                self.ble = b
                b.start()
            }
            let t = DispatchSource.makeTimerSource(queue: self.queue)
            t.schedule(deadline: .now() + 1, repeating: 1)
            t.setEventHandler { [weak self] in self?.helloTick() }
            t.resume()
            self.helloTimer = t
        }
    }

    /// Runs on `queue`.
    private func join(_ c: WifiCredentials) {
        credentials = c
        state = "joining \(c.ssid)"
        events("wifi_join", "ssid=\(c.ssid) host=\(c.hostIp)")
        let config = NEHotspotConfiguration(ssid: c.ssid, passphrase: c.passphrase, isWEP: false)
        config.joinOnce = false
        NEHotspotConfigurationManager.shared.apply(config) { [weak self] error in
            guard let self else { return }
            self.queue.async {
                if let error = error as NSError?,
                   !(error.domain == NEHotspotConfigurationErrorDomain
                     && error.code == NEHotspotConfigurationError.alreadyAssociated.rawValue) {
                    self.state = "join failed: \(error.localizedDescription)"
                    self.events("error", "hotspot join: \(error.domain) \(error.code) \(error.localizedDescription)")
                    return
                }
                self.events("wifi_joined", c.ssid)
                // Give DHCP a moment before the first packet.
                self.queue.asyncAfter(deadline: .now() + 2) { self.connect(c) }
            }
        }
    }

    /// Runs on `queue`.
    private func connect(_ c: WifiCredentials) {
        guard running else { return }
        disconnect("reconnect")
        let params = NWParameters.udp
        params.requiredInterfaceType = .wifi
        let conn = NWConnection(host: NWEndpoint.Host(c.hostIp), port: NWEndpoint.Port(rawValue: udpPort)!, using: params)
        let l = UdpLink(id: "udp:host", connection: conn)
        link = l
        conn.stateUpdateHandler = { [weak self] st in
            guard let self else { return }
            self.queue.async { self.onState(st, link: l) }
        }
        conn.start(queue: queue)
        receive(l)
    }

    private func onState(_ st: NWConnection.State, link l: UdpLink) {
        events("udp_state", "\(st)")
        switch st {
        case .ready:
            state = "on \(credentials?.ssid ?? "?"), talking to \(credentials?.hostIp ?? "?")"
            node.onLinkUp(l, sendHello: true)
        case .failed(let error):
            state = "udp failed: \(error)"
            if link === l, let c = credentials {
                queue.asyncAfter(deadline: .now() + 2) { self.connect(c) }
            }
        case .waiting(let error):
            state = "udp waiting: \(error)"
        default:
            break
        }
    }

    private func receive(_ l: UdpLink) {
        l.connection.receiveMessage { [weak self] data, _, _, error in
            guard let self else { return }
            if let data, !data.isEmpty {
                self.lastRx = nowMicros()
                self.node.onReceive(from: l, data)
            }
            if error == nil, self.link === l { self.receive(l) }
        }
    }

    /// HELLO every second until the host answers, and whenever the host goes quiet.
    private func helloTick() {
        guard let l = link, l.connection.state == .ready else { return }
        let quiet = nowMicros() - lastRx > 3_000_000
        if node.hostId == nil || quiet {
            l.send(Packet(type: Packet.hello, origin: node.nodeId, seq: 0, sentMicros: 0).encode())
        }
    }

    private func disconnect(_ reason: String) {
        guard let l = link else { return }
        link = nil
        l.connection.cancel()
        node.onLinkDown(l.id)
        events("udp_detached", reason)
    }

    func stop() {
        let b: BleMember? = queue.sync {
            running = false
            helloTimer?.cancel()
            helloTimer = nil
            disconnect("stopped")
            if let c = credentials { NEHotspotConfigurationManager.shared.removeConfiguration(forSSID: c.ssid) }
            state = "idle"
            let b = ble
            ble = nil
            return b
        }
        b?.stop()
    }

    var status: String {
        queue.sync { "Wi-Fi member: \(state) host=\(node.hostId.map { String(format: "%08x", $0) } ?? "?")" }
    }

    var rssi: Int? { nil }
}
