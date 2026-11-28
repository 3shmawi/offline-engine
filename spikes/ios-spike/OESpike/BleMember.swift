import CoreBluetooth
import Foundation
import SpikeCore

/// BLE member: scans for the host service, connects, reads host info and the PSM, then
/// opens an L2CAP channel. Reconnects automatically after any failure.
///
/// In `credentialsOnly` mode it reads the Wi-Fi credentials characteristic instead and
/// passes them to `onCredentials` (used by the Wi-Fi member).
final class BleMember: NSObject, Transport, CBCentralManagerDelegate, CBPeripheralDelegate {
    private let node: Node
    private let events: (String, String) -> Void
    private let credentialsOnly: Bool
    private let onCredentials: (String) -> Void
    private let queue = DispatchQueue(label: "oe.ble.member")
    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var link: L2CAPLink?
    private var best: (peripheral: CBPeripheral, rssi: Int)?
    private var running = false
    private var state = "idle"
    private var lastRssi: Int?
    private var attempt = 0
    private var generation = 0
    private let serviceUUID = CBUUID(string: Uuids.service)

    init(node: Node, events: @escaping (String, String) -> Void,
         credentialsOnly: Bool = false, onCredentials: @escaping (String) -> Void = { _ in }) {
        self.node = node
        self.events = events
        self.credentialsOnly = credentialsOnly
        self.onCredentials = onCredentials
    }

    func start() {
        queue.async {
            self.running = true
            self.central = CBCentralManager(delegate: self, queue: self.queue)
        }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        events("ble_state", "\(central.state.rawValue)")
        if central.state == .poweredOn && running && peripheral == nil { scan() }
    }

    private func scan() {
        guard running, central.state == .poweredOn else { return }
        generation += 1
        let gen = generation
        best = nil
        attempt += 1
        state = "scanning"
        events("scan_start", "attempt=\(attempt)")
        central.scanForPeripherals(withServices: [serviceUUID], options: nil)
        // Collect for 2 s, then connect to the strongest host; keep looking if none.
        queue.asyncAfter(deadline: .now() + 2) { [weak self] in self?.pickHost(gen) }
    }

    private func pickHost(_ gen: Int) {
        guard running, gen == generation else { return }
        guard let found = best else {
            queue.asyncAfter(deadline: .now() + 1) { [weak self] in self?.pickHost(gen) }
            return
        }
        central.stopScan()
        events("host_found", "\(found.peripheral.identifier.uuidString.prefix(8)) rssi=\(found.rssi)")
        lastRssi = found.rssi
        state = "connecting"
        peripheral = found.peripheral
        found.peripheral.delegate = self
        central.connect(found.peripheral, options: nil)
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let r = RSSI.intValue
        guard r < 0 else { return } // 127 = unavailable
        if best == nil || r > best!.rssi { best = (peripheral, r) }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        events("gatt_state", "connected")
        peripheral.discoverServices([serviceUUID])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        guard peripheral === self.peripheral else { return } // stale callback from an old attempt
        fail("connect failed: \(error?.localizedDescription ?? "unknown")")
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        guard peripheral === self.peripheral else { return } // stale callback from an old attempt
        if credentialsOnly && state == "got credentials" { return }
        fail("disconnected: \(error?.localizedDescription ?? "clean")")
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard let service = peripheral.services?.first(where: { $0.uuid == serviceUUID }) else {
            fail("service not found: \(error?.localizedDescription ?? "")")
            return
        }
        peripheral.discoverCharacteristics([Uuids.psm, Uuids.wifi, Uuids.info].map { CBUUID(string: $0) }, for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard let info = characteristic(Uuids.info, in: service) else {
            fail("characteristics missing: \(error?.localizedDescription ?? "")")
            return
        }
        peripheral.readValue(for: info)
    }

    private func characteristic(_ uuid: String, in service: CBService?) -> CBCharacteristic? {
        service?.characteristics?.first { $0.uuid == CBUUID(string: uuid) }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        if let error {
            fail("read \(c.uuid): \(error.localizedDescription)")
            return
        }
        let value = c.value ?? Data()
        switch c.uuid.uuidString.uppercased() {
        case Uuids.info:
            events("host_info", String(decoding: value, as: UTF8.self).replacingOccurrences(of: "\n", with: "|"))
            let next = credentialsOnly ? Uuids.wifi : Uuids.psm
            guard let ch = characteristic(next, in: c.service) else { fail("missing \(next)"); return }
            peripheral.readValue(for: ch)
        case Uuids.wifi:
            state = "got credentials"
            onCredentials(String(decoding: value, as: UTF8.self))
            central.cancelPeripheralConnection(peripheral)
        case Uuids.psm:
            guard value.count >= 2 else { fail("bad PSM value"); return }
            let psm = CBL2CAPPSM(UInt16(value[value.startIndex]) << 8 | UInt16(value[value.startIndex + 1]))
            state = "opening L2CAP psm=\(psm)"
            peripheral.openL2CAPChannel(psm)
        default:
            break
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didOpen channel: CBL2CAPChannel?, error: Error?) {
        guard let channel else {
            fail("L2CAP open: \(error?.localizedDescription ?? "nil channel")")
            return
        }
        let id = "ble:\(peripheral.identifier.uuidString.prefix(8))"
        let l = L2CAPLink(id: id, channel: channel,
            onPacket: { [weak self] l, data in self?.node.onReceive(from: l, data) },
            onClosed: { [weak self] l, reason in
                guard let self else { return }
                self.node.onLinkDown(l.id)
                self.queue.async { self.fail("link closed: \(reason)") }
            })
        link = l
        state = "connected psm=\(channel.psm)"
        events("l2cap_open", "psm=\(channel.psm)")
        node.onLinkUp(l)
    }

    func peripheral(_ peripheral: CBPeripheral, didReadRSSI RSSI: NSNumber, error: Error?) {
        if error == nil { lastRssi = RSSI.intValue }
    }

    /// Runs on `queue`. Tears down the attempt and scans again after 1 s.
    private func fail(_ reason: String) {
        guard running, state != "idle" else { return }
        events("member_reset", reason)
        cleanup()
        state = "waiting to retry"
        queue.asyncAfter(deadline: .now() + 1) { [weak self] in
            guard let self, self.running, self.peripheral == nil else { return }
            self.scan()
        }
    }

    private func cleanup() {
        generation += 1
        central?.stopScan()
        if let l = link {
            link = nil
            l.close("cleanup")
        }
        if let p = peripheral {
            peripheral = nil
            central?.cancelPeripheralConnection(p)
        }
    }

    /// Called once a second by the session.
    func pollRssi() {
        queue.async { if self.peripheral?.state == .connected { self.peripheral?.readRSSI() } }
    }

    func stop() {
        queue.sync {
            running = false
            cleanup()
            state = "idle"
        }
    }

    var status: String {
        queue.sync { "BLE member: \(state) queueDrops=\(link?.drops ?? 0)" }
    }

    var rssi: Int? { queue.sync { lastRssi } }
}
