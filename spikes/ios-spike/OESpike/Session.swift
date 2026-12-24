import AVFoundation
import Foundation
import SpikeCore
import UIKit

/// One test run: transport + probe node + timers + CSV logs. Mirrors the Android Session.
final class Session {
    let config: SpikeConfig
    let nodeId: UInt32
    let node: Node
    private let metrics: Metrics
    private let logger: CsvLogger
    private var transport: Transport!
    private var audio: AudioLoad?
    private let tickQueue = DispatchQueue(label: "oe.tick", qos: .userInteractive)
    private let statsQueue = DispatchQueue(label: "oe.stats")
    private var tickTimer: DispatchSourceTimer?
    private var statsTimer: DispatchSourceTimer?
    private let start: UInt64
    private let state = AppStateTracker()
    private var lastAppState = ""
    var onStatus: ((String) -> Void)?
    /// Called on the main queue with the PASS/FAIL text when a quick test or range test ends.
    var onFinished: ((String) -> Void)?
    private let summary: QuickSummary
    private let range: RangeTest?
    private var beep: AVAudioPlayer?
    private var elapsedS = 0
    private var finished = false

    init(config: SpikeConfig) throws {
        self.config = config
        summary = QuickSummary(judgeConnectTime: config.role == .member)
        let range = config.range ? RangeTest(copies: config.transport == .wifi ? RangeTest.wifiCopies : RangeTest.bleCopies) : nil
        self.range = range
        let start = nowMicros()
        self.start = start
        let stamp = DateFormatter()
        stamp.dateFormat = "yyyyMMdd-HHmmss"
        let name = "\(stamp.string(from: Date()))-\(config.transport == .ble ? "BLE" : "WIFI")-\(config.role.rawValue.uppercased())-\(config.label)"
            .replacingOccurrences(of: "[^A-Za-z0-9._-]", with: "_", options: .regularExpression)
        let log = try CsvLogger(name: name, start: start, withArrivals: config.range)
        logger = log
        // Locals: Swift forbids reading stored properties before all of them are set.
        let nodeId = UInt32.random(in: 1...UInt32.max)
        let metrics = Metrics()
        self.nodeId = nodeId
        self.metrics = metrics
        node = Node(nodeId: nodeId, role: config.role, metrics: metrics, clock: nowMicros,
                    events: { name, detail in log.event(name, detail) },
                    onArrival: range.map { range in
                        { origin, seq, sent, arrival in
                            log.arrival(origin: origin, seq: seq, sent: sent, arrival: arrival)
                            range.arrival(origin: origin, seq: seq, sentMicros: sent, arrivalMicros: arrival)
                        }
                    })
        node.packetSize = config.packetSize
        node.sending = config.sending
        let events: (String, String) -> Void = { name, detail in log.event(name, detail) }
        switch (config.transport, config.role) {
        case (.ble, .host): transport = BleHost(node: node, label: config.label, events: events)
        case (.ble, .member): transport = BleMember(node: node, events: events)
        case (.wifi, _): transport = WifiMember(node: node, manual: config.manualWifi, events: events)
        }
    }

    func begin() {
        logger.event("start", String(format: "node=%08x %@ %@ pkt=%d rate=%d sending=%@ audio=%@ device=%@ ios=%@",
            nodeId, config.transport.rawValue, config.role.rawValue, config.packetSize, config.rateHz,
            "\(config.sending)", "\(config.audioSession)", deviceModel(), UIDevice.current.systemVersion))
        if config.audioSession {
            let a = AudioLoad(events: { [logger] n, d in logger.event(n, d) })
            do {
                try a.start()
                audio = a
            } catch {
                logger.event("error", "audio session: \(error.localizedDescription)")
            }
        }
        if range != nil {
            beep = try? AVAudioPlayer(data: Beep.wav())
            beep?.prepareToPlay()
        }
        transport.start()
        let period = 1.0 / Double(max(1, min(200, config.rateHz)))
        let t = DispatchSource.makeTimerSource(flags: .strict, queue: tickQueue)
        t.schedule(deadline: .now() + period, repeating: period, leeway: .milliseconds(1))
        t.setEventHandler { [node] in node.tick() }
        t.resume()
        tickTimer = t
        let s = DispatchSource.makeTimerSource(queue: statsQueue)
        s.schedule(deadline: .now() + 1, repeating: 1)
        s.setEventHandler { [weak self] in self?.everySecond() }
        s.resume()
        statsTimer = s
    }

    private func everySecond() {
        (transport as? BleMember)?.pollRssi()
        let appState = state.current
        if appState != lastAppState {
            logger.event("app_state", appState)
            lastAppState = appState
        }
        let snap = metrics.snapshot(nowMicros: nowMicros())
        summary.add(snap, peers: node.peerCount)
        elapsedS += 1
        let battery = state.batteryPct
        let rssi = transport.rssi
        // The beep tells the riders to move. It plays while locked because the audio session is running.
        if let range, range.add(snap, peers: node.peerCount, rssi: rssi, nowS: Double(nowMicros()) / 1e6) {
            beep?.play()
            logger.event("range", range.status.replacingOccurrences(of: "\n", with: " | "))
        }
        func f(_ v: Double?) -> String { v.map { String(format: "%.2f", $0) } ?? "" }
        logger.metric([
            "ios", deviceModel(), config.transport == .ble ? "ble" : "wifi", config.role.rawValue, appState,
            "\(node.peerCount)", "\(snap.sent)", "\(snap.echoRecv)", f(snap.rttP50Ms), f(snap.rttP95Ms), f(snap.rttMaxMs),
            f(snap.echoLossPct), "\(snap.fwdRecv)", f(snap.fwdLossPct), f(snap.fwdJitterMs), "\(snap.rxBytes)",
            "\(snap.txBytes)", rssi.map(String.init) ?? "", battery.map(String.init) ?? "", audio == nil ? "0" : "1",
            range?.stop ?? "",
        ])
        func g(_ v: Double?) -> String { v.map { String(format: "%.1f", $0) } ?? "-" }
        var lines = [
            transport.status,
            String(format: "node %08x  peers %d  state %@  battery %@%%", nodeId, node.peerCount, appState, battery.map(String.init) ?? "?"),
            "sent \(snap.sent)/s  echoes \(snap.echoRecv)/s  rtt p50 \(g(snap.rttP50Ms)) p95 \(g(snap.rttP95Ms)) ms",
            "echo loss \(g(snap.echoLossPct))%  fwd \(snap.fwdRecv)/s loss \(g(snap.fwdLossPct))% jitter \(g(snap.fwdJitterMs)) ms",
            "rx \(snap.rxBytes) B/s  tx \(snap.txBytes) B/s  rssi \(rssi.map(String.init) ?? "-")",
        ]
        if audio != nil { lines.append("audio route: \(AudioLoad.currentRoute())") }
        lines.append("logs: \(logger.dir.lastPathComponent)")
        if config.durationS > 0 { lines.append("\ntime left: \(max(0, config.durationS - elapsedS)) s") }
        if let range { lines.insert(range.status + "\n", at: 0) }
        let text = lines.joined(separator: "\n")
        DispatchQueue.main.async { self.onStatus?(text) }
        if finished { return }
        if let range, range.finished {
            finish("range_result", range.result(), after: 2) // stopping ends the audio session: let the last beep play
        } else if range == nil && config.durationS > 0 && elapsedS >= config.durationS {
            finish("quick_result", summary.result().text, after: 0)
        }
    }

    private func finish(_ event: String, _ result: String, after seconds: Double) {
        finished = true
        logger.event(event, result.replacingOccurrences(of: "\n", with: " | "))
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds) { self.onFinished?(result) }
    }

    func end() {
        tickTimer?.cancel()
        statsTimer?.cancel()
        transport.stop()
        audio?.stop()
        logger.event("stop", "")
        logger.close()
    }
}

/// Tracks foreground / background / locked and battery level from main-thread notifications,
/// so timer threads can read them safely.
final class AppStateTracker {
    private let lock = NSLock()
    private var foreground = true
    private var locked = false
    private var battery: Int?
    private var observers = [NSObjectProtocol]()

    init() {
        DispatchQueue.main.async { self.setUp() }
    }

    private func setUp() {
        UIDevice.current.isBatteryMonitoringEnabled = true
        foreground = UIApplication.shared.applicationState != .background
        locked = !UIApplication.shared.isProtectedDataAvailable
        updateBattery()
        let nc = NotificationCenter.default
        let pairs: [(Notification.Name, () -> Void)] = [
            (UIApplication.didEnterBackgroundNotification, { [weak self] in self?.set(\.foreground, false) }),
            (UIApplication.willEnterForegroundNotification, { [weak self] in self?.set(\.foreground, true) }),
            (UIApplication.protectedDataWillBecomeUnavailableNotification, { [weak self] in self?.set(\.locked, true) }),
            (UIApplication.protectedDataDidBecomeAvailableNotification, { [weak self] in self?.set(\.locked, false) }),
            (UIDevice.batteryLevelDidChangeNotification, { [weak self] in self?.updateBattery() }),
        ]
        for (name, action) in pairs {
            observers.append(nc.addObserver(forName: name, object: nil, queue: .main) { _ in action() })
        }
    }

    private func set(_ key: ReferenceWritableKeyPath<AppStateTracker, Bool>, _ value: Bool) {
        lock.lock(); self[keyPath: key] = value; lock.unlock()
    }

    private func updateBattery() {
        let level = UIDevice.current.batteryLevel
        lock.lock(); battery = level < 0 ? nil : Int((level * 100).rounded()); lock.unlock()
    }

    /// "locked" needs a passcode: without one, iOS never reports protected data as unavailable.
    var current: String {
        lock.lock(); defer { lock.unlock() }
        if locked { return "locked" }
        return foreground ? "foreground" : "background"
    }

    var batteryPct: Int? { lock.lock(); defer { lock.unlock() }; return battery }

    deinit { observers.forEach { NotificationCenter.default.removeObserver($0) } }
}
