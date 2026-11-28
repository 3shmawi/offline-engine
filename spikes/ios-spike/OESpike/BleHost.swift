import CoreBluetooth
import Foundation
import SpikeCore

/// BLE host: publishes an insecure L2CAP channel, serves the GATT service (PSM, host info;
/// Wi-Fi credentials are always empty because iPhones can't host the hotspot) and
/// advertises the service UUID. Members open L2CAP channels to the published PSM.
///
/// Known iOS limit: when this app is in the background, iOS moves the advertised service
/// UUID to the Apple-only "overflow" area, so Android members cannot discover it (test T3).
final class BleHost: NSObject, Transport, CBPeripheralManagerDelegate {
    private let node: Node
    private let label: String
    private let events: (String, String) -> Void
    private let queue = DispatchQueue(label: "oe.ble.host")
    private var manager: CBPeripheralManager!
    private var psm: CBL2CAPPSM = 0
    private var links = [String: L2CAPLink]()
    private var running = false
    private var advertising = false
    private let serviceUUID = CBUUID(string: Uuids.service)

    init(node: Node, label: String, events: @escaping (String, String) -> Void) {
        self.node = node
        self.label = label
        self.events = events
    }

    func start() {
        queue.async {
            self.running = true
            self.manager = CBPeripheralManager(delegate: self, queue: self.queue)
        }
    }

    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        events("ble_state", "\(peripheral.state.rawValue)")
        guard peripheral.state == .poweredOn, running, psm == 0 else { return }
        peripheral.publishL2CAPChannel(withEncryption: false)
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didPublishL2CAPChannel PSM: CBL2CAPPSM, error: Error?) {
        if let error {
            events("error", "publish L2CAP: \(error.localizedDescription)")
            return
        }
        psm = PSM
        events("l2cap_listening", "psm=\(PSM)")
        let service = CBMutableService(type: serviceUUID, primary: true)
        service.characteristics = [Uuids.psm, Uuids.wifi, Uuids.info].map {
            CBMutableCharacteristic(type: CBUUID(string: $0), properties: .read, value: nil, permissions: .readable)
        }
        peripheral.add(service)
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        if let error {
            events("error", "add service: \(error.localizedDescription)")
            return
        }
        peripheral.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [serviceUUID]])
    }

    func peripheralManagerDidStartAdvertising(_ peripheral: CBPeripheralManager, error: Error?) {
        if let error {
            events("error", "advertising: \(error.localizedDescription)")
        } else {
            advertising = true
            events("advertising", "started")
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveRead request: CBATTRequest) {
        let value: Data?
        switch request.characteristic.uuid.uuidString.uppercased() {
        case Uuids.psm: value = Data([UInt8(psm >> 8), UInt8(psm & 0xFF)])
        case Uuids.wifi: value = Data()
        case Uuids.info: value = Data(String(format: "%08x\nios\n%@", node.nodeId, label).utf8)
        default: value = nil
        }
        guard let value else {
            peripheral.respond(to: request, withResult: .attributeNotFound)
            return
        }
        guard request.offset <= value.count else {
            peripheral.respond(to: request, withResult: .invalidOffset)
            return
        }
        request.value = value.subdata(in: request.offset..<value.count)
        peripheral.respond(to: request, withResult: .success)
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didOpen channel: CBL2CAPChannel?, error: Error?) {
        guard let channel else {
            events("error", "L2CAP open: \(error?.localizedDescription ?? "nil channel")")
            return
        }
        let id = "ble:\(channel.peer.identifier.uuidString.prefix(8))"
        let link = L2CAPLink(id: id, channel: channel,
            onPacket: { [weak self] l, data in self?.node.onReceive(from: l, data) },
            onClosed: { [weak self] l, reason in
                guard let self else { return }
                self.queue.async { self.links.removeValue(forKey: l.id) }
                self.node.onLinkDown(l.id)
                self.events("link_closed", "\(l.id) \(reason)")
            })
        links[id]?.close("replaced")
        links[id] = link
        node.onLinkUp(link)
    }

    func stop() {
        queue.sync {
            running = false
            manager?.stopAdvertising()
            if psm != 0 { manager?.unpublishL2CAPChannel(psm) }
            manager?.removeAllServices()
            let open = Array(links.values)
            links.removeAll()
            open.forEach { $0.close("stopped") }
            advertising = false
        }
    }

    var status: String {
        queue.sync {
            "BLE host psm=\(psm) adv=\(advertising) members=\(links.count) queueDrops=\(links.values.reduce(0) { $0 + $1.drops })"
        }
    }

    var rssi: Int? { nil }
}
