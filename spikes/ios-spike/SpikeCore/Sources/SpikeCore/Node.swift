import Foundation

/// A connection to one peer, provided by a transport (BLE L2CAP or UDP).
public protocol Link: AnyObject {
    var id: String { get }
    /// Sends one probe packet. Must not block; drop when congested.
    func send(_ packet: Data)
}

public enum Role: String, Sendable { case host, member }

/// Transport-independent probe logic (spikes/PROTOCOL.md → Roles). Same behaviour as
/// the Android `Node`. Thread-safe.
public final class Node: @unchecked Sendable {
    public let nodeId: UInt32
    public let role: Role
    private let metrics: Metrics
    private let clock: () -> UInt64
    private let events: (String, String) -> Void
    /// Called for every DATA packet from another device: origin, seq, sentMicros, arrival.
    private let onArrival: ((UInt32, UInt32, UInt64, UInt64) -> Void)?
    private let lock = NSLock()
    private var links = [String: Link]()
    private var seq: UInt32 = 0
    private var _hostId: UInt32?

    public var packetSize = 70
    public var sending = true

    public init(nodeId: UInt32, role: Role, metrics: Metrics, clock: @escaping () -> UInt64,
                events: @escaping (String, String) -> Void = { _, _ in },
                onArrival: ((UInt32, UInt32, UInt64, UInt64) -> Void)? = nil) {
        self.nodeId = nodeId
        self.role = role
        self.metrics = metrics
        self.clock = clock
        self.events = events
        self.onArrival = onArrival
    }

    public var hostId: UInt32? { lock.lock(); defer { lock.unlock() }; return _hostId }
    public var peerCount: Int { lock.lock(); defer { lock.unlock() }; return links.count }

    public func onLinkUp(_ link: Link, sendHello: Bool = true) {
        lock.lock(); links[link.id] = link; lock.unlock()
        events("peer_connected", link.id)
        if sendHello { sendTo(link, Packet(type: Packet.hello, origin: nodeId, seq: 0, sentMicros: clock()).encode()) }
    }

    public func onLinkDown(_ linkId: String) {
        lock.lock()
        let removed = links.removeValue(forKey: linkId) != nil
        if role == .member && links.isEmpty { _hostId = nil }
        lock.unlock()
        if removed { events("peer_disconnected", linkId) }
    }

    /// Called by the send timer, typically every 20 ms.
    public func tick() {
        lock.lock()
        guard sending, !links.isEmpty else { lock.unlock(); return }
        let current = seq
        seq &+= 1
        let targets = Array(links.values)
        lock.unlock()
        let now = clock()
        let packet = Packet(type: Packet.data, origin: nodeId, seq: current, sentMicros: now,
                            padLen: Packet.padFor(packetSize)).encode()
        for link in targets {
            metrics.onSent(peer: link.id, seq: current, sentMicros: now, bytes: packet.count)
            link.send(packet)
        }
    }

    public func onReceive(from link: Link, _ bytes: Data) {
        let now = clock()
        metrics.onRx(bytes.count)
        let p: Packet
        do {
            p = try Packet.decode(bytes)
        } catch {
            events("error", "decode from \(link.id): \(error)")
            return
        }
        lock.lock()
        if links[link.id] == nil { links[link.id] = link }
        lock.unlock()
        switch p.type {
        case Packet.hello: onHello(link, p)
        case Packet.echo:
            if p.origin == nodeId { metrics.onEcho(peer: link.id, seq: p.seq, sentMicros: p.sentMicros, nowMicros: now) }
        default: onData(link, p, bytes, now)
        }
    }

    private func onHello(_ link: Link, _ p: Packet) {
        if role == .host {
            sendTo(link, Packet(type: Packet.hello, origin: nodeId, seq: 0, sentMicros: clock()).encode())
            return
        }
        lock.lock()
        let changed = _hostId != p.origin
        _hostId = p.origin
        lock.unlock()
        if changed { events("host_identified", String(format: "%08x", p.origin)) }
    }

    private func onData(_ link: Link, _ p: Packet, _ raw: Data, _ now: UInt64) {
        if p.origin == nodeId { return }
        onArrival?(p.origin, p.seq, p.sentMicros, now)
        if role == .host {
            sendTo(link, p.toEcho().encode())
            metrics.onStreamPacket(origin: p.origin, seq: p.seq, sentMicros: p.sentMicros, arrivalMicros: now)
            lock.lock()
            let others = links.values.filter { $0.id != link.id }
            lock.unlock()
            for other in others { sendTo(other, raw) }
        } else if p.origin == hostId {
            sendTo(link, p.toEcho().encode())
        } else {
            metrics.onStreamPacket(origin: p.origin, seq: p.seq, sentMicros: p.sentMicros, arrivalMicros: now)
        }
    }

    private func sendTo(_ link: Link, _ packet: Data) {
        metrics.onTx(packet.count)
        link.send(packet)
    }
}
