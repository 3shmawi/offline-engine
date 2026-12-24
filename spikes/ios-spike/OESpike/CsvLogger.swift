import Foundation

/// Writes metrics.csv, events.csv and, for a range test, arrivals.csv into Documents/logs/<session>/
/// (visible in the Files app).
final class CsvLogger {
    static let metricsHeader =
        "ts_iso,elapsed_s,platform,device,transport,role,app_state,peers," +
        "sent,echo_recv,rtt_p50_ms,rtt_p95_ms,rtt_max_ms,echo_loss_pct," +
        "fwd_recv,fwd_loss_pct,fwd_jitter_ms,rx_bytes,tx_bytes,rssi_dbm,battery_pct,headset_load,stop"

    let dir: URL
    private let metrics: FileHandle
    private let events: FileHandle
    private let arrivals: FileHandle?
    private var arrivalRows = "origin,seq,sent_us,arrival_us\n" // written once a second
    private let start: UInt64
    private let lock = NSLock()
    private let iso = ISO8601DateFormatter()

    static var logsRoot: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("logs")
    }

    init(name: String, start: UInt64, withArrivals: Bool = false) throws {
        self.start = start
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        dir = CsvLogger.logsRoot.appendingPathComponent(name)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let m = dir.appendingPathComponent("metrics.csv")
        let e = dir.appendingPathComponent("events.csv")
        try Data((CsvLogger.metricsHeader + "\n").utf8).write(to: m)
        try Data("ts_iso,elapsed_s,event,detail\n".utf8).write(to: e)
        metrics = try FileHandle(forWritingTo: m)
        events = try FileHandle(forWritingTo: e)
        if withArrivals {
            let a = dir.appendingPathComponent("arrivals.csv")
            try Data().write(to: a)
            arrivals = try FileHandle(forWritingTo: a)
        } else {
            arrivals = nil
        }
        metrics.seekToEndOfFile()
        events.seekToEndOfFile()
    }

    private func prefix() -> [String] {
        [iso.string(from: Date()), String(format: "%.3f", Double(nowMicros() - start) / 1e6)]
    }

    func metric(_ fields: [String]) {
        write(metrics, prefix() + fields)
        lock.lock(); defer { lock.unlock() }
        flushArrivals()
    }

    /// One received packet: `sent` on the sender's clock, the arrival since this log began.
    func arrival(origin: UInt32, seq: UInt32, sent: UInt64, arrival: UInt64) {
        let row = String(format: "%08x", origin) + ",\(seq),\(sent),\(Int64(bitPattern: arrival &- start))\n"
        lock.lock(); defer { lock.unlock() }
        arrivalRows += row
    }

    /// Needs `lock`.
    private func flushArrivals() {
        arrivals?.write(Data(arrivalRows.utf8))
        arrivalRows = ""
    }

    func event(_ name: String, _ detail: String) {
        write(events, prefix() + [name, detail])
    }

    private func write(_ handle: FileHandle, _ fields: [String]) {
        let line = fields.map(Self.escape).joined(separator: ",") + "\n"
        lock.lock(); defer { lock.unlock() }
        handle.write(Data(line.utf8))
    }

    func close() {
        lock.lock(); defer { lock.unlock() }
        flushArrivals()
        try? metrics.close()
        try? events.close()
        try? arrivals?.close()
    }

    private static func escape(_ s: String) -> String {
        guard s.contains(where: { $0 == "," || $0 == "\"" || $0 == "\n" }) else { return s }
        return "\"" + s.replacingOccurrences(of: "\"", with: "\"\"").replacingOccurrences(of: "\n", with: " ") + "\""
    }

    /// Zips Documents/logs into one file for sharing (NSFileCoordinator's .forUploading makes a zip).
    static func zipAllLogs() -> URL? {
        var result: URL?
        var coordError: NSError?
        NSFileCoordinator().coordinate(readingItemAt: logsRoot, options: [.forUploading], error: &coordError) { zipURL in
            let dest = FileManager.default.temporaryDirectory
                .appendingPathComponent("oe-spike-logs-\(deviceModel()).zip")
            try? FileManager.default.removeItem(at: dest)
            do {
                try FileManager.default.copyItem(at: zipURL, to: dest)
                result = dest
            } catch {
                result = nil
            }
        }
        return result
    }
}
