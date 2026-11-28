import CoreBluetooth
import Foundation
import SpikeCore

/// A framed link over a CBL2CAPChannel. iOS exposes the channel as a pair of streams; they
/// run on a dedicated thread's run loop. Outgoing frames go through a bounded buffer, so a
/// slow link drops packets instead of stalling (voice semantics).
final class L2CAPLink: NSObject, Link, StreamDelegate {
    let id: String
    /// Must be retained: releasing the channel closes it.
    private let channel: CBL2CAPChannel
    private let onPacket: (L2CAPLink, Data) -> Void
    private let onClosed: (L2CAPLink, String) -> Void
    private let lock = NSLock()
    private var outBuffer = Data()
    private var decoder = FrameDecoder()
    private var closed = false
    private var runLoop: CFRunLoop?
    private(set) var drops = 0

    /// ~1 s of 70-byte packets at 50/s.
    private let maxBufferedBytes = 50 * 72

    init(id: String, channel: CBL2CAPChannel,
         onPacket: @escaping (L2CAPLink, Data) -> Void,
         onClosed: @escaping (L2CAPLink, String) -> Void) {
        self.id = id
        self.channel = channel
        self.onPacket = onPacket
        self.onClosed = onClosed
        super.init()
        let ready = DispatchSemaphore(value: 0)
        let thread = Thread { [weak self] in
            guard let self else { ready.signal(); return }
            self.runLoop = CFRunLoopGetCurrent()
            for stream in [channel.inputStream as Stream, channel.outputStream as Stream] {
                stream.delegate = self
                stream.schedule(in: .current, forMode: .default)
                stream.open()
            }
            ready.signal()
            while !self.isClosed {
                _ = RunLoop.current.run(mode: .default, before: Date(timeIntervalSinceNow: 0.25))
            }
            channel.inputStream.close()
            channel.outputStream.close()
            channel.inputStream.remove(from: .current, forMode: .default)
            channel.outputStream.remove(from: .current, forMode: .default)
        }
        thread.name = "l2cap-\(id)"
        thread.qualityOfService = .userInteractive
        thread.start()
        ready.wait()
    }

    private var isClosed: Bool { lock.lock(); defer { lock.unlock() }; return closed }

    func send(_ packet: Data) {
        lock.lock()
        if closed { lock.unlock(); return }
        if outBuffer.count + packet.count + 2 > maxBufferedBytes {
            drops += 1
            lock.unlock()
            return
        }
        outBuffer.append(Framing.frame(packet))
        lock.unlock()
        guard let rl = runLoop else { return }
        CFRunLoopPerformBlock(rl, CFRunLoopMode.defaultMode.rawValue) { [weak self] in self?.flush() }
        CFRunLoopWakeUp(rl)
    }

    /// Runs on the link thread.
    private func flush() {
        let out: OutputStream = channel.outputStream // IUO in the SDK; non-nil once open
        while out.hasSpaceAvailable {
            lock.lock()
            if outBuffer.isEmpty { lock.unlock(); return }
            let chunk = outBuffer
            lock.unlock()
            let written = chunk.withUnsafeBytes { raw -> Int in
                out.write(raw.bindMemory(to: UInt8.self).baseAddress!, maxLength: chunk.count)
            }
            if written <= 0 { return }
            lock.lock()
            outBuffer.removeFirst(min(written, outBuffer.count))
            lock.unlock()
        }
    }

    func stream(_ aStream: Stream, handle eventCode: Stream.Event) {
        switch eventCode {
        case .hasBytesAvailable:
            readAvailable()
        case .hasSpaceAvailable:
            flush()
        case .errorOccurred:
            close("stream error: \(aStream.streamError?.localizedDescription ?? "unknown")")
        case .endEncountered:
            close("stream ended")
        default:
            break
        }
    }

    private func readAvailable() {
        let input: InputStream = channel.inputStream
        var buf = [UInt8](repeating: 0, count: 4096)
        while input.hasBytesAvailable {
            let n = input.read(&buf, maxLength: buf.count)
            if n <= 0 { break }
            for frame in decoder.push(Data(buf[0..<n])) { onPacket(self, frame) }
        }
    }

    func close(_ reason: String) {
        lock.lock()
        if closed { lock.unlock(); return }
        closed = true
        lock.unlock()
        if let rl = runLoop { CFRunLoopWakeUp(rl) }
        onClosed(self, reason)
    }
}
