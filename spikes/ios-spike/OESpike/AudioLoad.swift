import AVFoundation
import Foundation

/// Call-mode audio session: `.playAndRecord` + `.voiceChat` with Bluetooth HFP allowed, and a
/// running AVAudioEngine that captures the mic (discarded) and plays silence.
///
/// Two purposes: (1) the radio and CPU load of a real call while the headset shares the
/// Bluetooth radio; (2) keeping the app running when the screen is locked (`audio`
/// background mode). The real intercom will work the same way: one continuous session.
final class AudioLoad {
    private let events: (String, String) -> Void
    private let engine = AVAudioEngine()
    private var observers = [NSObjectProtocol]()

    init(events: @escaping (String, String) -> Void) {
        self.events = events
    }

    func start() throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.allowBluetoothHFP, .defaultToSpeaker])
        try session.setActive(true)
        let input = engine.inputNode
        input.installTap(onBus: 0, bufferSize: 1024, format: input.outputFormat(forBus: 0)) { _, _ in }
        _ = engine.mainMixerNode // connects the output node so the engine renders (silence)
        engine.prepare()
        try engine.start()
        let nc = NotificationCenter.default
        observers.append(nc.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: nil) { [weak self] n in
            let reason = (n.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt) ?? 0
            self?.events("route_change", "reason=\(reason) route=\(AudioLoad.currentRoute())")
        })
        observers.append(nc.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: nil) { [weak self] n in
            guard let self else { return }
            let type = (n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt) ?? 0
            self.events("audio_interruption", "type=\(type)")
            if type == AVAudioSession.InterruptionType.ended.rawValue {
                do {
                    try AVAudioSession.sharedInstance().setActive(true)
                    try self.engine.start()
                } catch {
                    self.events("error", "audio restart: \(error.localizedDescription)")
                }
            }
        })
        events("headset_load", "started route=\(AudioLoad.currentRoute())")
    }

    static func currentRoute() -> String {
        let route = AVAudioSession.sharedInstance().currentRoute
        let ins = route.inputs.map { "\($0.portType.rawValue):\($0.portName)" }.joined(separator: "+")
        let outs = route.outputs.map { "\($0.portType.rawValue):\($0.portName)" }.joined(separator: "+")
        return "in=\(ins) out=\(outs)"
    }

    func stop() {
        observers.forEach { NotificationCenter.default.removeObserver($0) }
        observers.removeAll()
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        events("headset_load", "stopped")
    }
}
