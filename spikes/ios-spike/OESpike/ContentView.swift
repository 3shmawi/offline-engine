import SpikeCore
import SwiftUI
import UIKit

final class SpikeModel: ObservableObject {
    @Published var config = SpikeConfig(label: UIDevice.current.name.replacingOccurrences(of: " ", with: "-"))
    @Published var status = "Not running."
    @Published var running = false
    @Published var shareURL: URL?
    private var session: Session?

    static let quickTestS = 180

    /// Quick test: the iPhone always joins (Android hosts), 3 minutes, verdict at the end.
    func startQuick(_ transport: TransportKind) {
        var c = SpikeConfig(label: config.label)
        c.transport = transport
        c.role = .member
        c.durationS = Self.quickTestS
        run(c)
    }

    func start() {
        run(config)
    }

    private func run(_ base: SpikeConfig) {
        stop()
        var c = base
        if c.transport == .wifi { c.role = .member } // iPhones can't host a hotspot
        do {
            let s = try Session(config: c)
            s.onStatus = { [weak self] text in self?.status = text }
            s.onFinished = { [weak self] result in
                guard let self else { return }
                self.stop()
                self.status = "Quick test finished\n\n" + result
            }
            s.begin()
            session = s
            running = true
            status = "Starting…"
        } catch {
            status = "ERROR: \(error.localizedDescription)"
        }
    }

    func stop() {
        session?.end()
        session = nil
        running = false
    }

    func prepareShare() {
        shareURL = CsvLogger.zipAllLogs()
        if shareURL == nil { status = "No logs to share yet." }
    }
}

struct ContentView: View {
    @StateObject private var model = SpikeModel()

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text("Tap one test here and the SAME test on the Android phone. Android hosts, iPhone joins. Keep the phones about 1 m apart. Takes 3 minutes; the result appears below.")
                        .font(.footnote)
                    Button("Quick test: Bluetooth") { model.startQuick(.ble) }
                        .buttonStyle(.borderedProminent)
                    Button("Quick test: Wi-Fi (join Android hotspot)") { model.startQuick(.wifi) }
                        .buttonStyle(.borderedProminent)
                } header: {
                    Text("Quick test")
                }
                Section("Transport and role") {
                    Picker("Transport", selection: $model.config.transport) {
                        ForEach(TransportKind.allCases) { Text($0.rawValue).tag($0) }
                    }
                    Picker("Role", selection: $model.config.role) {
                        Text("Host").tag(Role.host)
                        Text("Member").tag(Role.member)
                    }
                    .pickerStyle(.segmented)
                    .disabled(model.config.transport == .wifi)
                    if model.config.transport == .wifi {
                        Text("iPhones can only join an Android hotspot (member role).")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
                Section("Settings") {
                    TextField("Device label", text: $model.config.label)
                    Stepper("Packet \(model.config.packetSize) bytes", value: $model.config.packetSize, in: 22...1000, step: 8)
                    Stepper("Rate \(model.config.rateHz) packets/s", value: $model.config.rateHz, in: 1...200, step: 5)
                    Toggle("Send traffic", isOn: $model.config.sending)
                    Toggle("Audio session (HFP load, keeps running when locked)", isOn: $model.config.audioSession)
                    if model.config.transport == .wifi {
                        TextField("Optional: ssid / pass / host IP (3 lines)", text: $model.config.manualWifi, axis: .vertical)
                            .lineLimit(3...4)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                    }
                }
                Section {
                    HStack {
                        Button(model.running ? "Restart" : "Start") { model.start() }
                        Spacer()
                        Button("Stop", role: .destructive) { model.stop() }.disabled(!model.running)
                        Spacer()
                        Button("Share logs") { model.prepareShare() }
                    }
                    .buttonStyle(.borderless)
                }
                Section("Live") {
                    Text(model.status)
                        .font(.system(.caption, design: .monospaced))
                        .textSelection(.enabled)
                }
            }
            .navigationTitle("OE Spike")
            .sheet(item: Binding(get: { model.shareURL.map(ShareItem.init) }, set: { _ in model.shareURL = nil })) { item in
                ActivityView(items: [item.url])
            }
        }
    }
}

struct ShareItem: Identifiable {
    let url: URL
    var id: String { url.path }
}

struct ActivityView: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
