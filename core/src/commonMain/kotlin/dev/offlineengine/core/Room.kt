package dev.offlineengine.core

/**
 * What a [Room] needs from a transport. Implemented per platform (BLE, Wi-Fi) and by the
 * test simulator. All calls are made from the room's dispatch thread.
 */
public interface RoomTransport {
    /** Put [bytes] on [linkId]. May drop silently (datagram semantics). */
    public fun send(linkId: String, bytes: ByteArray)

    /**
     * Close a link the room has given up on. The transport must NOT call [Room.onLinkDown] for it.
     * Bytes sent just before should still go out: they say goodbye (LEAVE, HOST_HANDOVER).
     */
    public fun closeLink(linkId: String)

    /** Become discoverable as host of the room with [roomTag] (§7). */
    public fun startHosting(roomTag: Long)

    /** Stop being discoverable as host. */
    public fun stopHosting()

    /**
     * Look for a host advertising [roomTag]; call [Room.onLinkUp] when connected. Keep looking until [stopSearching].
     * Also called on a phone that hosts: then look for *another* host, and scan rarely while somebody is
     * connected, because the scan takes radio time from the voice.
     */
    public fun findHost(roomTag: Long)

    public fun stopSearching()
}

/** App-facing events. Default implementations do nothing. */
public interface RoomListener {
    public fun onState(state: RoomState) {}
    public fun onRoster(roster: Roster) {}
    public fun onHostChanged(hostId: Int) {}
    public fun onData(sender: Int, appChannel: Int, bytes: ByteArray, reliable: Boolean) {}
    public fun onVoice(sender: Int, bytes: ByteArray) {}
    public fun onDiagnostic(event: String, detail: String) {}
}

public enum class RoomState { IDLE, JOINING, CONNECTED, HOSTING, RECONNECTING, REJECTED, LOST, CLOSED }

public data class RoomConfig(
    val capacity: Int = 8,
    val hostTimeoutMs: Long = 3_000,
    val linkTimeoutMs: Long = 3_000,
    val pingIntervalMs: Long = 1_000,
    val takeoverStepMs: Long = 3_000,
    val rejoinGraceMs: Long = 10_000,
)

/**
 * One device's view of a room (wire protocol §6, §8): host or member, star topology.
 *
 * Single-threaded and time-driven. The owner calls [onLinkUp], [onLinkDown], [onBytes] and
 * [tick] (every ~10 ms) from one thread, passing a monotonic clock in milliseconds.
 * Nothing here blocks or reads the clock itself, which makes it fully deterministic in tests.
 */
public class Room(
    roomId: ByteArray,
    roomKey: ByteArray,
    private val crypto: CryptoProvider,
    private val name: String,
    private val platform: Platform,
    private val transport: RoomTransport,
    private val listener: RoomListener = object : RoomListener {},
    private val config: RoomConfig = RoomConfig(),
) {
    private val keys = RoomKeys(roomId, roomKey, crypto)
    private val codec = FrameCodec(keys, crypto)
    private val receiver = Receiver(codec)
    private val seq = SeqCounter()
    private var relSeqOut = 1

    public val roomTag: Long get() = keys.roomTag

    public var state: RoomState = RoomState.IDLE
        private set
    public var memberId: Int = Frame.UNASSIGNED
        private set
    public var hostId: Int = Frame.UNASSIGNED
        private set
    public var roster: Roster = Roster(emptyList(), emptyList())
        private set
    private var rosterVersion = 0L

    private class LinkState(val id: String, val sinceMs: Long) {
        val queue = RetransmitQueue()
        val rtt = RttEstimator()
        var lastRxMs = sinceMs
        var lastPingMs = sinceMs
        var nextPingId = 1L
        var memberId: Int? = null
    }

    private val links = LinkedHashMap<String, LinkState>()

    // Host state
    private var joinServer: JoinServer? = null
    private val hosting: Boolean get() = joinServer != null
    private val missing = LinkedHashSet<Int>() // members who vanished without a LEAVE: maybe a room of their own now (§6.3)
    private var seeking = false
    private var seekAtMs = 0L
    private val reserved = HashMap<Int, Member>() // awaiting rejoin after a takeover
    private var reservedUntilMs = 0L
    private val everKnown = HashSet<Int>() // every memberId ever seen in this room's roster
    // Frames a dropped member never ACKed, re-offered if it rejoins (§6.2), with expiry.
    private val orphans = HashMap<Int, Pair<Long, List<Pair<RetransmitQueue.Key, ByteArray>>>>()
    // After a takeover: our own frames the old host never ACKed, offered to every rejoining member.
    private var takeoverCarry: List<Pair<RetransmitQueue.Key, ByteArray>> = emptyList()

    // Member state
    private var carry: List<Pair<RetransmitQueue.Key, ByteArray>> = emptyList() // unACKed own frames from the last host link
    private var joinClient: JoinClient? = null
    private var hostLink: String? = null
    private var lostAtMs = 0L
    private var candidates: List<Int> = emptyList()
    private var previousId: Int? = null
    private var toldHostId = Frame.UNASSIGNED

    // ---- lifecycle ----

    /** Create the room and host it. The creator is member 1. */
    public fun create(nowMs: Long) {
        check(state == RoomState.IDLE)
        memberId = 1
        hostId = 1
        toldHostId = 1
        roster = Roster(listOf(Member(1, platform, true, name)), emptyList())
        startHost(nowMs, firstNewId = 2)
    }

    /** Join a room from its invite. Connects when the transport reports a link. */
    public fun join(nowMs: Long) {
        check(state == RoomState.IDLE)
        setState(RoomState.JOINING)
        transport.findHost(keys.roomTag)
    }

    /** Leave gracefully (LEAVE is best effort, then everything is closed). */
    public fun leave(nowMs: Long) {
        if (state == RoomState.CLOSED) return
        if (memberId != Frame.UNASSIGNED) {
            val bye = Control.encode(Control.Leave(memberId, 0))
            for (l in links.values) if (l.memberId != null || l.id == hostLink) sendOwn(l, Channels.CONTROL, bye, reliable = false, nowMs)
        }
        shutdown()
        setState(RoomState.CLOSED)
    }

    private fun shutdown() {
        links.keys.toList().forEach { transport.closeLink(it) }
        links.clear()
        hostLink = null
        joinClient = null
        joinServer = null
        transport.stopHosting()
        transport.stopSearching()
    }

    // ---- transport events ----

    /** [toHost]: true if this device opened the link after [RoomTransport.findHost], false if the other one did. */
    public fun onLinkUp(linkId: String, nowMs: Long, toHost: Boolean) {
        links[linkId] = LinkState(linkId, nowMs)
        diag("link_up", linkId)
        val useful = if (toHost) hostLink == null && (hosting || state == RoomState.JOINING || state == RoomState.RECONNECTING) else hosting
        if (!useful) return dropLink(linkId, nowMs) // the other side tries again at once, not after a timeout
        if (!toHost) return // the member speaks first
        hostLink = linkId
        seeking = false
        transport.stopSearching()
        val groupSize = if (hosting) 1 + joined() else null
        val c = JoinClient(codec, keys, crypto, name, platform, previousMemberId = previousId, groupSize = groupSize)
        joinClient = c
        transport.send(linkId, c.start(nowMs))
    }

    public fun onLinkDown(linkId: String, nowMs: Long) {
        val l = links.remove(linkId) ?: return
        receiver.forgetLink(linkId)
        diag("link_down", linkId)
        if (linkId == hostLink) {
            hostLink = null
            joinClient = null
            if (hosting) {
                seekAtMs = nowMs + SEEK_RETRY_MS
                return
            }
            carry = carry + l.queue.drain().filter { it.first.sender == memberId && carry.none { c -> c.first == it.first } }
            when (state) {
                RoomState.JOINING, RoomState.RECONNECTING -> transport.findHost(keys.roomTag)
                RoomState.CONNECTED -> hostLost(nowMs)
                else -> {}
            }
        } else if (hosting) {
            joinServer?.forgetLink(linkId)
            l.memberId?.let { id ->
                val pending = l.queue.drain()
                if (pending.isNotEmpty()) orphans[id] = (nowMs + config.rejoinGraceMs) to pending
                missing += id
                removeMember(id, nowMs)
            }
        }
    }

    public fun onBytes(linkId: String, bytes: ByteArray, nowMs: Long) {
        val l = links[linkId] ?: return
        if (bytes.size < FrameCodec.HEADER_SIZE) return
        when {
            linkId == hostLink && joinClient != null -> joinReceive(l, bytes, nowMs)
            hosting -> hostReceive(l, Be.u16(bytes, 8), bytes, nowMs)
            linkId == hostLink && state == RoomState.CONNECTED -> memberReceive(l, bytes, nowMs)
        }
    }

    /** Timers: join retries, PINGs, ACK flushes, retransmissions, liveness, takeover, reunion. */
    public fun tick(nowMs: Long) {
        val c = joinClient
        val link = hostLink
        if (c != null && link != null) {
            c.poll(nowMs)?.let { transport.send(link, it) }
            if (c.state == JoinClient.State.TimedOut) {
                diag("join_timeout", link)
                dropLink(link, nowMs)
            }
        }
        if (hosting) {
            orphans.entries.removeAll { it.value.first <= nowMs }
            if (nowMs >= reservedUntilMs && joined() > 0) takeoverCarry = emptyList()
            if (reserved.isNotEmpty() && nowMs >= reservedUntilMs) {
                diag("rejoin_grace_over", reserved.keys.toString())
                reserved.clear()
                rosterChanged(nowMs)
            }
            seek(nowMs)
        } else if (state == RoomState.RECONNECTING && hostLink == null) {
            takeoverTick(nowMs)
        }
        if (hosting || state == RoomState.CONNECTED) {
            deliverData(receiver.pollOrdered(nowMs))
            linkTimers(nowMs)
        }
    }

    // ---- app API ----

    /** Broadcast to the room on an app channel (0–255). Reliable = delivered in order to everyone. */
    public fun send(appChannel: Int, bytes: ByteArray, reliable: Boolean, nowMs: Long) {
        require(appChannel in 0..255)
        check(state == RoomState.CONNECTED || state == RoomState.HOSTING) { "not connected" }
        if (targets().isEmpty()) return // alone: nobody to hear it, and no number used up
        val payload: ByteArray
        val channel: Int
        if (reliable) {
            val r = relSeqOut
            relSeqOut = if (relSeqOut == 0xFFFF) 0 else relSeqOut + 1
            payload = byteArrayOf((r ushr 8).toByte(), r.toByte(), appChannel.toByte()) + bytes
            channel = Channels.DATA_RELIABLE
        } else {
            payload = byteArrayOf(appChannel.toByte()) + bytes
            channel = Channels.DATA_UNRELIABLE
        }
        broadcastOwn(channel, payload, reliable, nowMs)
    }

    /** Voice frame (channel 3): unreliable, forwarded by the host. Format is Stage 3's. */
    public fun sendVoice(bytes: ByteArray, nowMs: Long) {
        if (state == RoomState.CONNECTED || state == RoomState.HOSTING) broadcastOwn(Channels.VOICE, bytes, false, nowMs)
    }

    // ---- host ----

    private fun startHost(nowMs: Long, firstNewId: Int) {
        previousId = memberId
        joinServer = JoinServer(codec, keys, memberId, seq, config.capacity, firstNewId)
        if (missing.isEmpty()) hostingForReal()
        transport.startHosting(keys.roomTag)
        rosterChanged(nowMs)
    }

    /** A phone that lost the group and hosts alone is still RECONNECTING for the app, until somebody joins it. */
    private fun hostingForReal() {
        setState(RoomState.HOSTING)
        tellHost()
    }

    private fun joined(): Int = links.values.count { it.memberId != null }

    /**
     * §6.3: look for the other part of the room. The larger part doesn't: it stays where it is, and
     * its voice keeps the radio. At least one of any two parts has at most half of the members.
     */
    private fun seek(nowMs: Long) {
        val wanted = 1 + joined() <= missing.size
        if (wanted && !seeking && hostLink == null && nowMs >= seekAtMs) {
            seeking = true
            transport.findHost(keys.roomTag)
        } else if (!wanted && seeking) {
            seeking = false
            transport.stopSearching()
        }
    }

    /** A member comes back, or another host brings its part of the room (§6.2, §6.3). */
    private fun onRejoin(req: Control.JoinReq, nowMs: Long): JoinServer.Rejoin {
        val id = req.previousMemberId
        val attempt = hostLink
        return when {
            id == null || id == memberId -> JoinServer.Rejoin.NEW_ID
            // Its old link has not timed out yet. It asks again after 1 s and 3 s.
            links.values.any { it.memberId == id } -> JoinServer.Rejoin.IGNORE
            req.groupSize == null || attempt == null -> JoinServer.Rejoin.SAME_ID
            // Both hosts ask at the same time: Android stays host, then the lower id.
            rank(req.platform, id) < rank(platform, memberId) -> JoinServer.Rejoin.REFUSE
            else -> {
                dropLink(attempt, nowMs)
                JoinServer.Rejoin.SAME_ID
            }
        }
    }

    private fun rank(platform: Platform, id: Int): Int = id + if (platform == Platform.ANDROID) 0 else 0x10000

    /** This host joined another one: send the members there, and become a member. */
    private fun handOver(to: LinkState, newHostId: Int, nowMs: Long) {
        val msg = Control.encode(Control.HostHandover(newHostId, rosterVersion))
        val mine = takeoverCarry + orphans.values.flatMap { it.second }
        for (l in links.values.toList()) {
            if (l === to) continue
            if (l.memberId != null) sendOwn(l, Channels.CONTROL, msg, reliable = false, nowMs)
            links.remove(l.id)
            receiver.forgetLink(l.id)
            transport.closeLink(l.id)
        }
        carry = mine.filter { it.first.sender == memberId }.distinctBy { it.first }.sortedBy { it.first.seq }
        takeoverCarry = emptyList()
        orphans.clear()
        reserved.clear()
        missing.clear()
        joinServer = null
        transport.stopHosting()
    }

    private fun hostReceive(l: LinkState, sender: Int, bytes: ByteArray, nowMs: Long) {
        if (sender == Frame.UNASSIGNED) {
            hostJoin(l, bytes, nowMs)
            return
        }
        val from = l.memberId ?: return // only joined links may talk
        when (val r = receiver.receive(l.id, bytes, nowMs)) {
            is Receiver.Result.Fresh -> {
                l.lastRxMs = nowMs
                if (r.frame.sender != from) {
                    diag("spoofed_sender", "${l.id} claims ${r.frame.sender}")
                    return
                }
                deliver(l, r, nowMs)
                if (r.frame.channel != Channels.CONTROL) forward(l, r.frame, bytes, nowMs)
            }
            Receiver.Result.Duplicate -> l.lastRxMs = nowMs
            is Receiver.Result.Dropped -> {}
        }
    }

    private fun hostJoin(l: LinkState, bytes: ByteArray, nowMs: Long) {
        val js = joinServer ?: return
        val out = js.handle(
            linkId = l.id,
            bytes = bytes,
            memberCount = roster.members.size,
            hostMicros = nowMs * 1_000,
            rosterWith = { id, n, p -> onWire(rosterIncluding(Member(id, p, false, n))) },
            onRejoin = { req -> onRejoin(req, nowMs) },
            isUsed = { id -> id in everKnown },
        )
        when (out) {
            is JoinServer.Outcome.Accepted -> {
                l.lastRxMs = nowMs
                transport.send(l.id, out.reply)
                if (!out.isRetry) {
                    l.memberId = out.memberId
                    reserved.remove(out.memberId)
                    missing.remove(out.memberId)
                    hostingForReal()
                    val m = Member(out.memberId, out.platform, false, out.name)
                    roster = rosterIncluding(m)
                    diag(if (out.isRejoin) "member_rejoined" else "member_joined", "${out.memberId} ${out.name}")
                    deliverData(receiver.setBaseline(out.memberId, 1, nowMs, onlyIfUnknown = out.isRejoin))
                    rosterChanged(nowMs)
                    if (out.isRejoin) {
                        val again = (orphans.remove(out.memberId)?.second ?: emptyList()) + takeoverCarry
                        for ((key, bytes) in again) l.queue.offer(key, bytes, nowMs, l.rtt.rtoMs)?.let { transport.send(l.id, it) }
                    }
                }
            }
            is JoinServer.Outcome.Rejected -> transport.send(l.id, out.reply)
            JoinServer.Outcome.Ignored -> {}
        }
    }

    /** Host: stamp each entry with the next relSeq it expects from that member (§5 baselines), and list who is missing. */
    private fun onWire(r: Roster): Roster = r.copy(
        members = r.members.map { m -> m.copy(nextRelSeq = if (m.memberId == memberId) relSeqOut else receiver.nextNew(m.memberId)) },
        missing = missing.filter { id -> r.members.none { it.memberId == id } }.takeLast(MAX_MISSING),
    )

    /** Roster with [m] added or replaced; successors = Android members first, then join order. */
    private fun rosterIncluding(m: Member): Roster {
        val members = roster.members.filter { it.memberId != m.memberId } + m
        return Roster(members, successorsOf(members))
    }

    private fun successorsOf(members: List<Member>): List<Int> {
        val others = members.filter { !it.isHost }.sortedBy { it.memberId }
        return others.filter { it.platform == Platform.ANDROID }.map { it.memberId } +
            others.filter { it.platform != Platform.ANDROID }.map { it.memberId }
    }

    private fun removeMember(id: Int, nowMs: Long) {
        if (roster.members.none { it.memberId == id }) return
        val members = roster.members.filter { it.memberId != id }
        roster = Roster(members, successorsOf(members))
        diag("member_left", "$id")
        rosterChanged(nowMs)
    }

    private fun rosterChanged(nowMs: Long) {
        rosterVersion++
        roster.members.forEach { everKnown += it.memberId }
        reserved.keys.forEach { everKnown += it }
        val members = roster.members.filter { !reserved.containsKey(it.memberId) || links.values.any { l -> l.memberId == it.memberId } }
        if (members.size != roster.members.size) roster = Roster(members, successorsOf(members))
        if (state != RoomState.RECONNECTING) listener.onRoster(roster) // until then the app keeps the last known one
        if (!hosting) return
        // Reserved (not yet rejoined) members stay in the broadcast roster so successors stay consistent.
        val wireMembers = roster.members + reserved.values.filter { r -> roster.members.none { it.memberId == r.memberId } }
        val wire = onWire(Roster(wireMembers, successorsOf(wireMembers)))
        val msg = Control.encode(Control.RosterUpdate(rosterVersion, wire))
        for (l in links.values) if (l.memberId != null) sendOwn(l, Channels.CONTROL, msg, reliable = true, nowMs)
    }

    /** Host: pass a member's fresh frame on to everyone else, unchanged (§1). */
    private fun forward(from: LinkState, frame: Frame, bytes: ByteArray, nowMs: Long) {
        for (l in links.values) {
            if (l === from || l.memberId == null) continue
            if (frame.ackRequested) {
                l.queue.offer(RetransmitQueue.Key(frame.sender, frame.seq), bytes, nowMs, l.rtt.rtoMs)?.let { transport.send(l.id, it) }
            } else {
                transport.send(l.id, bytes)
            }
        }
    }

    // ---- member ----

    private fun joinReceive(l: LinkState, bytes: ByteArray, nowMs: Long) {
        val c = joinClient ?: return
        if (!c.onFrame(bytes)) return
        when (val st = c.state) {
            is JoinClient.State.Joined -> {
                l.lastRxMs = nowMs
                if (hosting) handOver(l, st.hostId, nowMs)
                memberId = st.memberId
                hostId = st.hostId
                previousId = st.memberId
                roster = st.roster
                rosterVersion = 0 // roster versions are per host: accept this host's numbering from now on
                joinClient = null
                // §5 baselines: start every sender where the host is; anything sent while we were away is skipped.
                receiver.resetOrdering()
                for (m in st.roster.members) if (m.memberId != memberId) deliverData(receiver.setBaseline(m.memberId, m.nextRelSeq, nowMs))
                resumeOwn(l, st.roster.members.firstOrNull { it.memberId == memberId }?.nextRelSeq ?: 1, nowMs)
                setState(RoomState.CONNECTED)
                listener.onRoster(roster)
                tellHost()
            }
            is JoinClient.State.Rejected -> {
                diag("join_rejected", "reason=${st.reason}")
                if (hosting && (joined() > 0 || st.reason != Control.REJECT_FULL)) return dropLink(l.id, nowMs) // keep this part, try later
                shutdown()
                setState(RoomState.REJECTED)
            }
            else -> {}
        }
    }

    /**
     * Continue the own channel-1 stream where this host expects it ([next], §6.3). Unlike the frames
     * already sent, the numbers used in another part of the room are free again.
     */
    private fun resumeOwn(l: LinkState, next: Int, nowMs: Long) {
        val again = carry.filter { (key, bytes) -> key.sender == memberId && bytes[11].toInt() == Channels.DATA_RELIABLE }
        carry = emptyList()
        val numbers = again.map { ownRelSeq(it.second) }.toSet()
        val used = (relSeqOut - next).toShort().toInt()
        val holes = (0 until used).map { (next + it) and 0xFFFF }.filter { it !in numbers }
        if (again.isEmpty() || used < 0 || holes.size > MAX_HOLES) {
            relSeqOut = next
            return
        }
        for ((key, bytes) in again) l.queue.offer(key, bytes, nowMs, l.rtt.rtoMs)?.let { transport.send(l.id, it) }
        // Numbers this host never saw and never will: say so, or everybody waits for them (§5).
        for (n in holes) sendOwn(l, Channels.DATA_RELIABLE, byteArrayOf((n ushr 8).toByte(), n.toByte()), reliable = true, nowMs)
    }

    private fun ownRelSeq(bytes: ByteArray): Int = Be.u16((codec.open(bytes) as Opened.Ok).frame.payload, 0)

    private fun memberReceive(l: LinkState, bytes: ByteArray, nowMs: Long) {
        when (val r = receiver.receive(l.id, bytes, nowMs)) {
            is Receiver.Result.Fresh -> {
                l.lastRxMs = nowMs
                deliver(l, r, nowMs)
            }
            Receiver.Result.Duplicate -> l.lastRxMs = nowMs
            is Receiver.Result.Dropped -> {}
        }
    }

    /** [waitMs]: time to find a new host that is known to exist, before anybody takes over. */
    private fun hostLost(nowMs: Long, waitMs: Long = 0) {
        diag("host_lost", "$hostId")
        lostAtMs = nowMs + waitMs
        candidates = roster.successors.filter { it != hostId }
        setState(RoomState.RECONNECTING)
        transport.findHost(keys.roomTag)
        takeoverTick(nowMs)
    }

    /** §6.2 schedule: candidate i takes over at i × takeoverStep after detection. */
    private fun takeoverTick(nowMs: Long) {
        if (nowMs < lostAtMs) return
        val slot = ((nowMs - lostAtMs) / config.takeoverStepMs).toInt()
        if (slot >= candidates.size) {
            if (candidates.isEmpty() || nowMs - lostAtMs >= candidates.size * config.takeoverStepMs + config.hostTimeoutMs) {
                diag("room_lost", "no candidate left")
                transport.stopSearching()
                setState(RoomState.LOST)
            }
            return
        }
        if (candidates[slot] == memberId) becomeHost(nowMs)
    }

    private fun becomeHost(nowMs: Long) {
        transport.stopSearching()
        val oldHost = hostId
        diag("takeover", "old=$oldHost new=$memberId")
        hostId = memberId
        missing.clear()
        missing += roster.missing + roster.members.map { it.memberId } - memberId
        reserved.clear()
        roster.members.filter { it.memberId != oldHost && it.memberId != memberId }.forEach { reserved[it.memberId] = it.copy(isHost = false) }
        reservedUntilMs = nowMs + config.rejoinGraceMs
        val me = Member(memberId, platform, true, name)
        roster = Roster(listOf(me) + reserved.values, successorsOf(listOf(me) + reserved.values))
        // A random start, because the old host may be alive and give out ids too. The same id for two
        // phones would mean the same key and the same nonces (§4).
        val firstNewId = 0x100 + Be.u16(crypto.randomBytes(2), 0) % 0xF000
        takeoverCarry = carry
        carry = emptyList()
        startHost(nowMs, firstNewId)
    }

    // ---- shared ----

    private fun deliver(l: LinkState, r: Receiver.Result.Fresh, nowMs: Long) {
        for (d in r.deliveries) when (d) {
            is Receiver.Delivery.ControlMsg -> control(l, d.sender, d.message, nowMs)
            is Receiver.Delivery.Data -> listener.onData(d.sender, d.appChannel, d.bytes, d.reliable)
            is Receiver.Delivery.Voice -> listener.onVoice(d.sender, d.bytes)
        }
    }

    private fun deliverData(ds: List<Receiver.Delivery>) {
        for (d in ds) if (d is Receiver.Delivery.Data) listener.onData(d.sender, d.appChannel, d.bytes, d.reliable)
    }

    private fun control(l: LinkState, sender: Int, m: Control, nowMs: Long) {
        when (m) {
            is Control.Ping -> sendOwn(l, Channels.CONTROL, Control.encode(Control.Pong(m.pingId, m.micros)), false, nowMs)
            is Control.Pong -> l.rtt.update((nowMs * 1_000 - m.echoedMicros) / 1_000.0)
            is Control.Ack -> m.entries.forEach { l.queue.ack(RetransmitQueue.Key(it.sender, it.seq)) }
            is Control.RosterUpdate -> if (state == RoomState.CONNECTED && sender == hostId && m.rosterVersion > rosterVersion) {
                rosterVersion = m.rosterVersion
                val known = roster.members.map { it.memberId }.toSet()
                for (nm in m.roster.members) if (nm.memberId != memberId && nm.memberId !in known) {
                    deliverData(receiver.setBaseline(nm.memberId, nm.nextRelSeq, nowMs, onlyIfUnknown = true))
                }
                roster = m.roster
                listener.onRoster(roster)
            }
            is Control.Leave -> if (hosting && sender == m.memberId) {
                l.memberId = null // gone for good, not missing
                dropLink(l.id, nowMs)
                removeMember(m.memberId, nowMs)
            } else if (state == RoomState.CONNECTED && sender == hostId) {
                // The host left: take over without waiting for the timeout, and don't look for it later.
                roster = roster.copy(members = roster.members.filter { it.memberId != hostId })
                dropLink(l.id, nowMs)
            }
            is Control.HostHandover -> if (state == RoomState.CONNECTED && sender == hostId) {
                transport.closeLink(l.id)
                links.remove(l.id)
                receiver.forgetLink(l.id)
                hostLink = null
                carry = l.queue.drain().filter { it.first.sender == memberId }
                hostLost(nowMs, waitMs = config.rejoinGraceMs)
            }
            else -> {}
        }
    }

    private fun linkTimers(nowMs: Long) {
        for (l in links.values.toList()) {
            if (l.id == hostLink && joinClient != null) continue // still asking to join
            if (l.memberId == null && l.id != hostLink) {
                // A link that never joined: give it the join timeout, then drop it.
                if (nowMs - l.sinceMs > JoinClient.TIMEOUT_MS) dropLink(l.id, nowMs)
                continue
            }
            receiver.pollAck(l.id, nowMs)?.let { sendOwn(l, Channels.CONTROL, Control.encode(it), false, nowMs) }
            val p = l.queue.poll(nowMs, l.rtt.rtoMs)
            p.send.forEach { transport.send(l.id, it) }
            if (p.abandoned.isNotEmpty()) diag("reliable_abandoned", "${l.id} ${p.abandoned.size}")
            if (nowMs - l.lastPingMs >= config.pingIntervalMs) {
                l.lastPingMs = nowMs
                sendOwn(l, Channels.CONTROL, Control.encode(Control.Ping(l.nextPingId++ and 0xFFFFFFFFL, nowMs * 1_000)), false, nowMs)
            }
            val timeout = if (l.id == hostLink) config.hostTimeoutMs else config.linkTimeoutMs
            if (nowMs - l.lastRxMs > timeout || p.abandoned.isNotEmpty()) {
                diag("link_timeout", l.id)
                dropLink(l.id, nowMs)
            }
        }
    }

    private fun dropLink(linkId: String, nowMs: Long) {
        transport.closeLink(linkId)
        onLinkDown(linkId, nowMs)
    }

    private fun targets(): List<LinkState> =
        if (hosting) links.values.filter { it.memberId != null } else listOfNotNull(hostLink?.let { links[it] })

    private fun broadcastOwn(channel: Int, payload: ByteArray, reliable: Boolean, nowMs: Long) {
        val targets = targets()
        if (targets.isEmpty()) return
        val s = seq.next()
        val bytes = codec.seal(Frame(if (reliable) Frame.FLAG_ACK_REQUESTED else 0, keys.roomTag, memberId, 0, channel, s, payload))
        for (l in targets) transmit(l, s, bytes, reliable, nowMs)
    }

    private fun sendOwn(l: LinkState, channel: Int, payload: ByteArray, reliable: Boolean, nowMs: Long) {
        val s = seq.next()
        val bytes = codec.seal(Frame(if (reliable) Frame.FLAG_ACK_REQUESTED else 0, keys.roomTag, memberId, 0, channel, s, payload))
        transmit(l, s, bytes, reliable, nowMs)
    }

    private fun transmit(l: LinkState, s: Long, bytes: ByteArray, reliable: Boolean, nowMs: Long) {
        if (reliable) {
            l.queue.offer(RetransmitQueue.Key(memberId, s), bytes, nowMs, l.rtt.rtoMs)?.let { transport.send(l.id, it) }
        } else {
            transport.send(l.id, bytes)
        }
    }

    private fun setState(s: RoomState) {
        if (state == s) return
        state = s
        listener.onState(s)
    }

    private fun tellHost() {
        if (toldHostId != Frame.UNASSIGNED && toldHostId != hostId) listener.onHostChanged(hostId)
        toldHostId = hostId
    }

    private fun diag(event: String, detail: String) = listener.onDiagnostic(event, detail)

    private companion object {
        /** After an attempt to join another host failed. */
        const val SEEK_RETRY_MS = 5_000L

        /** At most this many unused channel-1 numbers are filled: half of the receivers' buffer (§5). */
        const val MAX_HOLES = 128

        /** The roster has to fit into one frame. */
        const val MAX_MISSING = 16
    }
}
