import Foundation
import SpikeCore

/// Monotonic clock in microseconds (same role as Android's elapsedRealtimeNanos).
func nowMicros() -> UInt64 { DispatchTime.now().uptimeNanoseconds / 1_000 }

enum TransportKind: String, CaseIterable, Identifiable {
    case ble = "BLE L2CAP"
    case wifi = "Wi-Fi (join Android hotspot)"
    var id: String { rawValue }
}

struct SpikeConfig {
    var transport: TransportKind = .ble
    var role: Role = .member
    var label = ""
    var packetSize = 70
    var rateHz = 50
    var sending = true
    /// Call-mode audio session (HFP to a headset). Also what keeps the app alive in the background.
    var audioSession = true
    /// Optional manual Wi-Fi credentials: "ssid\npassphrase\nhostIp".
    var manualWifi = ""
    /// Stop automatically after this many seconds (0 = run until Stop).
    var durationS = 0
    /// Range test: the guided walk of `RangeTest`; also logs every received packet.
    var range = false
}

enum Uuids {
    static let service = "6F450001-8E2A-4B1C-9D6E-0A1B2C3D4E5F"
    static let psm = "6F450002-8E2A-4B1C-9D6E-0A1B2C3D4E5F"
    static let wifi = "6F450003-8E2A-4B1C-9D6E-0A1B2C3D4E5F"
    static let info = "6F450004-8E2A-4B1C-9D6E-0A1B2C3D4E5F"
}

let udpPort: UInt16 = 47000

/// A running transport.
protocol Transport: AnyObject {
    func start()
    func stop()
    var status: String { get }
    var rssi: Int? { get }
}

/// Parsed "ssid\npassphrase\nhostIp[\nsecurity]" (PROTOCOL.md → Wi-Fi credentials).
struct WifiCredentials {
    let ssid: String
    let passphrase: String
    let hostIp: String

    init?(_ text: String) {
        let parts = text.trimmingCharacters(in: .whitespacesAndNewlines)
            .components(separatedBy: "\n").map { $0.trimmingCharacters(in: .whitespaces) }
        guard parts.count >= 3, !parts[0].isEmpty, !parts[2].isEmpty else { return nil }
        ssid = parts[0]
        passphrase = parts[1]
        hostIp = parts[2]
    }
}

/// Hardware model identifier, e.g. "iPhone15,2".
func deviceModel() -> String {
    var info = utsname()
    uname(&info)
    return withUnsafeBytes(of: &info.machine) { raw in
        String(decoding: raw.prefix(while: { $0 != 0 }), as: UTF8.self)
    }
}
