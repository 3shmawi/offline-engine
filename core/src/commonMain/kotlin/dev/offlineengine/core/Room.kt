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
     * What was sent on it just before (a LEAVE) should still go out.
     */
    public fun closeLink(linkId: String)

    /** Become discoverable as host of the room with [roomTag] (§7). */
    public fun startHosting(roomTag: Long)

    /** Stop being discoverable as host. */
    public fun stopHosting()

    /**
     * Look for a host advertising [roomTag] (never this device itself); call [Room.onLinkUp] with
     * `outgoing = true` when connected. Keep looking until [stopSearching].
     * A host calls this too, to find a second host of its room (§6.3): hosting must go on meanwhile.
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

public enum class RoomState {
    IDLE, JOINING, CONNECTED, HOSTING,

    /** Cut off from everyone else in the room. The engine keeps looking for them; nothing can be sent. */
    RECONNECTING,
    REJECTED, CLOSED,
}

public data class RoomConfig(
    val capacity: Int = 8,
    val hostTimeoutMs: Long = 3_000,
    val linkTimeoutMs: Long = 3_000,
    val pingIntervalMs: Long = 1_000,
    val takeoverStepMs: Long = 3_000,
    val rejoinGraceMs: Long = 10_000,
    /** A host with members looks for a second host this long... */
    val hostSearchMs: Long = 5_000,
    /** ...at the start of every such period (§6.3). A host that is cut off never stops looking. */
    val hostSearchPeriodMs: Long = 15_000,
    /** How long members look for the new host after HOST_HANDOVER before the takeover schedule starts. */
    val handoverGraceMs: Long = 5_000,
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

    /** The host. While [RoomState.RECONNECTING], the last one this device was in contact with. */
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
        /** Host: the first relSeq of each sender that goes out on this link (§5 baselines). */
        val bases = HashMap<Int, Int>()
    }

    /** An attempt to join another host with all members (§6.3). [claim] is what we offered. */
    private class Merge(val link: String, val client: JoinClient, val claim: Claim)

    /**
     * What decides between two hosts (§6.3): one with members beats one that is alone, then Android
     * beats iPhone (an iPhone host in the background can only be found by iPhones), then more
     * members, then the lower memberId.
     */
    private class Claim(val members: Int, val platform: Platform, val memberId: Int) {
        fun beats(o: Claim): Boolean = when {
            (members > 1) != (o.members > 1) -> members > 1
            (platform == Platform.ANDROID) != (o.platform == Platform.ANDROID) -> platform == Platform.ANDROID
            members != o.members -> members > o.members
            else -> memberId < o.memberId
        }
    }

    /** Link to a former member of ours after we yielded: finish delivery, then send it to the new host. */
    private class Leaving(val link: LinkState, val sinceMs: Long) {
        var told = false
    }

    private val links = LinkedHashMap<String, LinkState>()
    private var searching = false

    // Host state
    private var hosting = false // also true while cut off and reported as RECONNECTING
    private var tookOver = false
    private var nextId = 2
    private val missing = HashSet<Int>() // members that dropped out without a LEAVE
    private var merge: Merge? = null
    private var burstsFromMs = 0L
    private var noMergeUntilMs = 0L
    private var joinServer: JoinServer? = null
    private val reserved = HashMap<Int, Member>() // awaiting rejoin after a takeover
    private var reservedUntilMs = 0L
    private val everKnown = HashSet<Int>() // every memberId ever seen in this room's roster
    // Frames a dropped member never ACKed, re-offered if it rejoins (§6.2), with expiry.
    private val orphans = HashMap<Int, Pair<Long, List<Pair<RetransmitQueue.Key, ByteArray>>>>()

    // Our own frames that nobody ACKed when the contact broke: for the next host, or as host for every
    // member that rejoins. Kept while this device is alone, then for rejoinGrace after the first one is back.
    private var carry: List<Pair<RetransmitQueue.Key, ByteArray>> = emptyList()
    private var carryUntilMs = Long.MAX_VALUE

    private val leaving = LinkedHashMap<String, Leaving>()

    // Member state
    private var joinClient: JoinClient? = null
    private var hostLink: String? = null
    private var lostAtMs = 0L
    private var handedOver = false // the host yielded and sent us to another one
    private var hostLeft = false // the host said LEAVE: it is not coming back
    private var candidates: List<Int> = emptyList()
    private var previousId: Int? = null

    // ---- lifecycle ----

    /** Create the room and host it. The creator is member 1. */
    public fun create(nowMs: Long) {
        check(state == RoomState.IDLE)
        memberId = 1
        hostId = 1
        roster = Roster(listOf(Member(1, platform, true, name)), emptyList())
        startHost(nowMs)
    }

    /** Join a room from its invite. Connects when the transport reports a link. */
    public fun join(nowMs: Long) {
        check(state == RoomState.IDLE)
        setState(RoomState.JOINING)
        startSearch()
    }

    /**
     * Leave gracefully, then close everything. LEAVE is best effort. It goes out three times, because
     * without it the others take this device for one that dropped out and keep looking for it (§6.3).
     */
    public fun leave(nowMs: Long) {
        if (state == RoomState.CLOSED) return
        if (memberId != Frame.UNASSIGNED) {
            val bye = Control.encode(Control.Leave(memberId, 0))
            for (l in links.values) if (l.memberId != null || l.id == hostLink) repeat(3) { sendOwn(l, Channels.CONTROL, bye, reliable = false, nowMs) }
        }
        shutdown()
        setState(RoomState.CLOSED)
    }

    private fun shutdown() {
        (links.keys + leaving.keys).forEach { transport.closeLink(it) }
        links.clear()
        leaving.clear()
        hostLink = null
        joinClient = null
        merge = null
        hosting = false
        transport.stopHosting()
        stopSearch()
    }

    private fun startSearch() {
        if (searching) return
        searching = true
        transport.findHost(keys.roomTag)
    }

    private fun stopSearch() {
        searching = false
        transport.stopSearching()
    }

    // ---- transport events ----

    /** A link is up. [outgoing] = this device opened it, to a host that [RoomTransport.findHost] found. */
    public fun onLinkUp(linkId: String, nowMs: Long, outgoing: Boolean) {
        val l = LinkState(linkId, nowMs)
        links[linkId] = l
        diag("link_up", linkId)
        when {
            hosting && !outgoing -> {} // the other side speaks first
            hosting && merge == null -> offerToJoin(l, nowMs)
            outgoing && hostLink == null && (state == RoomState.JOINING || state == RoomState.RECONNECTING) -> {
                hostLink = linkId
                stopSearch()
                val c = JoinClient(codec, keys, crypto, name, platform, previousMemberId = previousId)
                joinClient = c
                transport.send(linkId, c.start(nowMs))
            }
            else -> { // already talking to a host, or no longer one
                links.remove(linkId)
                transport.closeLink(linkId)
            }
        }
    }

    public fun onLinkDown(linkId: String, nowMs: Long): Unit = linkGone(linkId, nowMs, left = false)

    /** [left]: the member on this link said LEAVE. */
    private fun linkGone(linkId: String, nowMs: Long, left: Boolean) {
        if (leaving.remove(linkId) != null) receiver.forgetLink(linkId)
        val l = links.remove(linkId) ?: return
        receiver.forgetLink(linkId)
        diag("link_down", linkId)
        if (hosting) {
            if (merge?.link == linkId) merge = null
            joinServer?.forgetLink(linkId)
            l.memberId?.let { id ->
                if (!left) {
                    val pending = l.queue.drain().filter { relSeqOf(it.second) != null }
                    if (pending.isNotEmpty()) orphans[id] = (nowMs + config.rejoinGraceMs) to pending
                    if (membersOnLinks() == 0) { // now alone, for who knows how long
                        keepOwn(orphans.values.flatMap { it.second })
                        carryUntilMs = Long.MAX_VALUE
                    }
                    if (missing.isEmpty()) burstsFromMs = nowMs
                    missing += id
                }
                removeMember(id, nowMs)
            }
        } else if (linkId == hostLink) {
            keepOwn(l.queue.drain())
            hostLink = null
            joinClient = null
            when (state) {
                RoomState.JOINING, RoomState.RECONNECTING -> startSearch()
                RoomState.CONNECTED -> {
                    val takeoverFromMs = if (handedOver) nowMs + config.handoverGraceMs else nowMs
                    handedOver = false
                    hostLost(nowMs, takeoverFromMs)
                }
                else -> {}
            }
        }
    }

    public fun onBytes(linkId: String, bytes: ByteArray, nowMs: Long) {
        if (bytes.size < FrameCodec.HEADER_SIZE) return
        leaving[linkId]?.let { return leavingReceive(it.link, bytes, nowMs) }
        val l = links[linkId] ?: return
        val sender = Be.u16(bytes, 8)
        when {
            hosting -> if (linkId == merge?.link && sender != Frame.UNASSIGNED) mergeReceive(l, bytes, nowMs) else hostReceive(l, sender, bytes, nowMs)
            linkId != hostLink -> {}
            state == RoomState.JOINING || state == RoomState.RECONNECTING -> joinReceive(l, bytes, nowMs)
            state == RoomState.CONNECTED -> memberReceive(l, bytes, nowMs)
        }
    }

    /** Timers: join retries, PINGs, ACK flushes, retransmissions, liveness, takeover, search for a second host. */
    public fun tick(nowMs: Long) {
        leaving.values.toList().forEach { leavingTimers(it, nowMs) }
        if (hosting) {
            orphans.entries.removeAll { it.value.first <= nowMs }
            if (nowMs >= carryUntilMs) carry = emptyList()
            if (reserved.isNotEmpty() && nowMs >= reservedUntilMs) {
                diag("rejoin_grace_over", reserved.keys.toString())
                reserved.clear()
                rosterChanged(nowMs)
            }
            mergeTimers(nowMs)
        } else if (state == RoomState.JOINING || state == RoomState.RECONNECTING) {
            val c = joinClient
            val link = hostLink
            if (c != null && link != null) {
                c.poll(nowMs)?.let { transport.send(link, it) }
                if (c.state == JoinClient.State.TimedOut) {
                    diag("join_timeout", link)
                    dropLink(link, nowMs)
                }
            }
            if (state == RoomState.RECONNECTING && hostLink == null) takeoverTick(nowMs)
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

    private fun startHost(nowMs: Long) {
        hosting = true
        joinServer = JoinServer(codec, keys, memberId, seq, config.capacity, ::newMemberId)
        transport.startHosting(keys.roomTag)
        rosterChanged(nowMs)
    }

    /**
     * §6.2: the creator counts up from 2 until it first stops hosting. Any other host may have a
     * second host beside it, so it picks at random from a range the creator never counts into.
     * One id for two devices would mean one key and the same nonces for both.
     */
    private fun newMemberId(): Int {
        while (!tookOver && nextId < FIRST_RANDOM_ID) {
            val id = nextId++
            if (id !in everKnown) return id
        }
        while (true) {
            val id = Be.u16(crypto.randomBytes(2), 0)
            if (id in FIRST_RANDOM_ID until Frame.UNASSIGNED && id !in everKnown) return id
        }
    }

    private fun membersOnLinks() = links.values.count { it.memberId != null }

    /** HOSTING, or RECONNECTING while everybody else has dropped out (the app must not take that for a working room). */
    private fun showHostState() {
        if (missing.isNotEmpty() && membersOnLinks() == 0) {
            setState(RoomState.RECONNECTING)
            return
        }
        setState(RoomState.HOSTING)
        if (hostId != memberId) {
            hostId = memberId
            listener.onHostChanged(memberId)
        }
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
        val req = js.open(bytes) ?: return
        val previous = req.previousMemberId
        val offered = req.hostMembers
        if (l.memberId == null) {
            if (offered != null && previous != null) {
                if (1 + membersOnLinks() + offered > config.capacity) {
                    transport.send(l.id, js.full(req).reply)
                    return
                }
                // Compare with what we last offered ourselves, so that both hosts decide on the same numbers.
                if (Claim(offered, req.platform, previous).beats(merge?.claim ?: claim())) {
                    if (merge == null) offerToJoin(l, nowMs)
                    return
                }
            }
            val holder = links.values.firstOrNull { it.memberId == previous && previous != null }
            if (holder != null) {
                // The member is back before its old link timed out here. Replace that link once it is
                // silent; until then ignore the request (it is repeated), so a replay can't cut off a live member.
                if (nowMs - holder.lastRxMs >= config.pingIntervalMs * 3 / 2) dropLink(holder.id, nowMs)
                else if (nowMs - l.sinceMs <= config.linkTimeoutMs) return
            }
        }
        var again: List<Pair<RetransmitQueue.Key, ByteArray>> = emptyList()
        var againSeqs: Map<Int, Set<Int>> = emptyMap()
        val out = js.handle(
            linkId = l.id,
            req = req,
            memberCount = roster.members.size,
            hostMicros = nowMs * 1_000,
            rosterWith = { id, n, p ->
                if (l.memberId == null && id == previous) {
                    again = (orphans.remove(id)?.second.orEmpty() + carry).distinctBy { it.first }
                    againSeqs = again.groupBy({ it.first.sender }, { relSeqOf(it.second)!! }).mapValues { it.value.toSet() }
                }
                val r = rosterIncluding(Member(id, p, false, n))
                // Frames that are sent again come before the next new one.
                if (l.memberId == null) for (sender in r.members.map { it.memberId } + againSeqs.keys) {
                    val next = nextRelSeqOf(sender)
                    l.bases[sender] = againSeqs[sender]?.filter { ((next - it) and 0xFFFF) < 0x8000 }?.maxByOrNull { (next - it) and 0xFFFF } ?: next
                }
                stamped(r, l)
            },
            canRejoin = { id -> id != memberId && links.values.none { it.memberId == id } },
            isFormer = { id -> id in everKnown },
        )
        when (out) {
            is JoinServer.Outcome.Accepted -> {
                l.lastRxMs = nowMs
                transport.send(l.id, out.reply)
                if (!out.isRetry) {
                    if (offered != null) endMerge(keepLink = l.id) // it joins us, so we must not also join it
                    if (carryUntilMs == Long.MAX_VALUE) carryUntilMs = nowMs + config.rejoinGraceMs
                    l.memberId = out.memberId
                    reserved.remove(out.memberId)
                    missing.remove(out.memberId)
                    roster = rosterIncluding(Member(out.memberId, out.platform, false, out.name))
                    diag(if (out.isRejoin) "member_rejoined" else "member_joined", "${out.memberId} ${out.name}")
                    deliverData(receiver.setBaseline(out.memberId, 1, nowMs, onlyIfUnknown = out.isRejoin))
                    rosterChanged(nowMs)
                    for (id in l.bases.keys - out.memberId) skipPassedOn(l, id, againSeqs[id].orEmpty(), nowMs)
                    for ((key, frame) in again) l.queue.offer(key, frame, nowMs, l.rtt.rtoMs)?.let { transport.send(l.id, it) }
                }
            }
            is JoinServer.Outcome.Rejected -> transport.send(l.id, out.reply)
            JoinServer.Outcome.Ignored -> {}
        }
    }

    /**
     * A sender is new to link [l]: name the relSeqs after its baseline that were dealt with before
     * the link existed. They will not come on it, except those in [again].
     */
    private fun skipPassedOn(l: LinkState, sender: Int, again: Set<Int>, nowMs: Long) =
        sendSkips(l, sender, gaps(l.bases.getValue(sender), nextRelSeqOf(sender), again) + ranges((receiver.settledAhead(sender) - again).sorted()), nowMs)

    private fun nextRelSeqOf(id: Int) = if (id == memberId) relSeqOut else receiver.nextExpected(id)

    /** [r] with the baseline of each member for link [l] (§5). It stays the same for as long as the link lives. */
    private fun stamped(r: Roster, l: LinkState): Roster =
        r.copy(members = r.members.map { m -> m.copy(nextRelSeq = l.bases.getOrPut(m.memberId) { nextRelSeqOf(m.memberId) }) })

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
        showHostState()
        listener.onRoster(roster)
        // Reserved (not yet rejoined) members stay in the broadcast roster so successors stay consistent.
        val wireMembers = roster.members + reserved.values.filter { r -> roster.members.none { it.memberId == r.memberId } }
        val wire = Roster(wireMembers, successorsOf(wireMembers))
        for (l in links.values) {
            if (l.memberId == null) continue
            val new = wire.members.map { it.memberId }.filter { it !in l.bases && it != l.memberId }
            sendOwn(l, Channels.CONTROL, Control.encode(Control.RosterUpdate(rosterVersion, stamped(wire, l))), reliable = true, nowMs)
            for (id in new) skipPassedOn(l, id, emptySet(), nowMs)
        }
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
            is JoinClient.State.Joined -> joined(l, st, nowMs)
            is JoinClient.State.Rejected -> {
                diag("join_rejected", "reason=${st.reason}")
                if (state == RoomState.RECONNECTING) { // a member never gives up: search on, and take over when its turn comes
                    dropLink(l.id, nowMs)
                    return
                }
                shutdown()
                setState(RoomState.REJECTED)
            }
            else -> {}
        }
    }

    private fun joined(l: LinkState, st: JoinClient.State.Joined, nowMs: Long) {
        l.lastRxMs = nowMs
        val hostChanged = hostId != Frame.UNASSIGNED && hostId != st.hostId
        // Frames under another id would be refused. That only happens if somebody else holds our id.
        val again = if (st.memberId == memberId) carry else emptyList()
        carry = emptyList()
        memberId = st.memberId
        hostId = st.hostId
        hostLeft = false
        previousId = st.memberId
        roster = st.roster
        rosterVersion = 0 // roster versions are per host: accept this host's numbering from now on
        roster.members.forEach { everKnown += it.memberId }
        joinClient = null
        // §5: start every sender where this host starts it...
        receiver.newHost()
        applyBaselines(roster, nowMs)
        // ...and tell it which of our own messages it will never get, before sending the rest again.
        val expected = roster.members.firstOrNull { it.memberId == memberId }?.nextRelSeq ?: 1
        sendSkips(l, memberId, gaps(expected, relSeqOut, again.mapNotNull { relSeqOf(it.second) }.toSet()), nowMs)
        for ((key, bytes) in again) l.queue.offer(key, bytes, nowMs, l.rtt.rtoMs)?.let { transport.send(l.id, it) }
        setState(RoomState.CONNECTED)
        listener.onRoster(roster)
        if (hostChanged) listener.onHostChanged(hostId)
    }

    private fun applyBaselines(r: Roster, nowMs: Long) {
        for (m in r.members) if (m.memberId != memberId) deliverData(receiver.baseline(m.memberId, m.nextRelSeq, nowMs))
    }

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

    /** The takeover schedule starts at [takeoverFromMs]. */
    private fun hostLost(nowMs: Long, takeoverFromMs: Long = nowMs) {
        diag("host_lost", "$hostId")
        lostAtMs = takeoverFromMs
        candidates = roster.successors.filter { it != hostId }
        setState(RoomState.RECONNECTING)
        startSearch()
        takeoverTick(nowMs)
    }

    /**
     * §6.2 schedule: candidate i takes over at i × takeoverStep after detection, or later if it was
     * busy with a join attempt then. Nobody gives up: a host that ends up alone keeps looking (§6.3).
     */
    private fun takeoverTick(nowMs: Long) {
        val slot = candidates.indexOf(memberId).let { if (it >= 0) it else candidates.size }
        if (nowMs - lostAtMs >= slot * config.takeoverStepMs) becomeHost(nowMs)
    }

    private fun becomeHost(nowMs: Long) {
        val oldHost = hostId
        diag("takeover", "old=$oldHost new=$memberId")
        tookOver = true
        burstsFromMs = nowMs
        noMergeUntilMs = 0
        reserved.clear()
        roster.members.filter { it.memberId != oldHost && it.memberId != memberId }.forEach { reserved[it.memberId] = it.copy(isHost = false) }
        reservedUntilMs = nowMs + config.rejoinGraceMs
        missing.clear()
        missing += reserved.keys
        if (!hostLeft) missing += oldHost
        everKnown += oldHost
        val me = Member(memberId, platform, true, name)
        roster = Roster(listOf(me) + reserved.values, successorsOf(listOf(me) + reserved.values))
        carryUntilMs = Long.MAX_VALUE
        startHost(nowMs)
    }

    // ---- two hosts of one room (§6.3) ----

    private fun claim() = Claim(1 + membersOnLinks(), platform, memberId)

    /** Ask the host at the other end of [l] to take us and our members. We stay host until it says yes. */
    private fun offerToJoin(l: LinkState, nowMs: Long) {
        stopSearch()
        val claim = claim()
        val c = JoinClient(codec, keys, crypto, name, platform, previousMemberId = memberId, hostMembers = claim.members)
        merge = Merge(l.id, c, claim)
        diag("merge_offer", "${l.id} members=${claim.members}")
        transport.send(l.id, c.start(nowMs))
    }

    /** Drop our own offer, if any. Its link closes too, unless it is [keepLink]. */
    private fun endMerge(keepLink: String? = null) {
        val link = merge?.link ?: return
        merge = null
        if (link == keepLink) return
        links.remove(link)
        transport.closeLink(link)
    }

    private fun mergeReceive(l: LinkState, bytes: ByteArray, nowMs: Long) {
        val c = merge?.client ?: return
        if (!c.onFrame(bytes)) return
        when (val st = c.state) {
            is JoinClient.State.Joined -> yieldTo(l, st, nowMs)
            is JoinClient.State.Rejected -> { // too many people for one room
                diag("merge_rejected", "reason=${st.reason}")
                noMergeUntilMs = nowMs + MERGE_REJECTED_WAIT_MS
                endMerge()
            }
            else -> {}
        }
    }

    /** The other host took us in: stop hosting and bring our members along. */
    private fun yieldTo(l: LinkState, st: JoinClient.State.Joined, nowMs: Long) {
        diag("host_yield", "to=${st.hostId}")
        merge = null
        hosting = false
        joinServer = null
        transport.stopHosting()
        stopSearch()
        for (other in links.values.filter { it !== l }) {
            links.remove(other.id)
            if (other.memberId != null) leaving[other.id] = Leaving(other, nowMs) else transport.closeLink(other.id)
        }
        reserved.clear()
        missing.clear()
        orphans.clear()
        hostLink = l.id
        joined(l, st, nowMs)
    }

    /**
     * A former member after we yielded: first deliver what is still on the way to it, then send
     * HOST_HANDOVER. It answers by closing the link.
     */
    private fun leavingTimers(x: Leaving, nowMs: Long) {
        val l = x.link
        receiver.pollAck(l.id, nowMs)?.let { sendOwn(l, Channels.CONTROL, Control.encode(it), false, nowMs) }
        if (!x.told && (l.queue.isEmpty || nowMs - x.sinceMs >= HANDOVER_DRAIN_MS)) {
            x.told = true
            sendOwn(l, Channels.CONTROL, Control.encode(Control.HostHandover(hostId, rosterVersion)), true, nowMs)
        }
        l.queue.poll(nowMs, l.rtt.rtoMs).send.forEach { transport.send(l.id, it) }
        if (nowMs - x.sinceMs >= HANDOVER_MAX_MS) {
            leaving.remove(l.id)
            receiver.forgetLink(l.id)
            transport.closeLink(l.id)
        }
    }

    /** Only ACKs count here. Data stays un-ACKed, so the member sends it again through the new host. */
    private fun leavingReceive(l: LinkState, bytes: ByteArray, nowMs: Long) {
        if (bytes[11].toInt() != Channels.CONTROL) return
        val fresh = receiver.receive(l.id, bytes, nowMs) as? Receiver.Result.Fresh ?: return
        for (d in fresh.deliveries) {
            val ack = (d as? Receiver.Delivery.ControlMsg)?.message as? Control.Ack ?: continue
            ack.entries.forEach { l.queue.ack(RetransmitQueue.Key(it.sender, it.seq)) }
        }
    }

    private fun mergeTimers(nowMs: Long) {
        merge?.let { m ->
            m.client.poll(nowMs)?.let { transport.send(m.link, it) }
            if (m.client.state == JoinClient.State.TimedOut) {
                diag("merge_timeout", m.link)
                endMerge()
            }
        }
        val search = merge == null && nowMs >= noMergeUntilMs && when {
            state == RoomState.RECONNECTING -> true
            tookOver || missing.isNotEmpty() -> (nowMs - burstsFromMs) % config.hostSearchPeriodMs < config.hostSearchMs
            else -> false // the creator with nobody missing: there can't be a second host that doesn't look for us
        }
        if (search) startSearch() else if (searching) stopSearch()
    }

    // ---- shared ----

    /** Adds our own data-reliable frames in [frames] to [carry]. */
    private fun keepOwn(frames: List<Pair<RetransmitQueue.Key, ByteArray>>) {
        carry = (carry + frames.filter { it.first.sender == memberId && relSeqOf(it.second) != null }).distinctBy { it.first }.sortedBy { it.first.seq }
    }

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
                roster = m.roster
                roster.members.forEach { everKnown += it.memberId }
                applyBaselines(roster, nowMs)
                listener.onRoster(roster)
            }
            is Control.Leave -> if (hosting && sender == m.memberId) {
                transport.closeLink(l.id)
                linkGone(l.id, nowMs, left = true)
            } else if (state == RoomState.CONNECTED && sender == hostId) {
                hostLeft = true
                dropLink(l.id, nowMs) // take over without waiting for the timeout
            }
            is Control.HostHandover -> if (state == RoomState.CONNECTED && sender == hostId) {
                diag("handover", "from=$hostId to=${m.newHostId}")
                handedOver = true
                dropLink(l.id, nowMs)
            }
            is Control.RelSkip -> if (hosting && sender == m.sender) {
                val (unseen, data) = receiver.skip(m.sender, m.ranges, nowMs)
                deliverData(data)
                for (o in links.values) if (o !== l && o.memberId != null) sendSkips(o, m.sender, unseen, nowMs)
            } else if (state == RoomState.CONNECTED && sender == hostId && m.sender != memberId) {
                deliverData(receiver.skip(m.sender, m.ranges, nowMs).second)
            }
            else -> {}
        }
    }

    private fun linkTimers(nowMs: Long) {
        for (l in links.values.toList()) {
            if (l.id == merge?.link) continue // has its own timeout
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

    private fun broadcastOwn(channel: Int, payload: ByteArray, reliable: Boolean, nowMs: Long) {
        val targets = if (hosting) links.values.filter { it.memberId != null } else listOfNotNull(hostLink?.let { links[it] })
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

    /** The relSeq of a sealed data-reliable frame, null for any other frame. */
    private fun relSeqOf(bytes: ByteArray): Int? {
        if (bytes[11].toInt() != Channels.DATA_RELIABLE) return null
        return (codec.open(bytes) as? Opened.Ok)?.let { Be.u16(it.frame.payload, 0) }
    }

    /** The relSeqs from [from] up to [to] (exclusive) that are not in [have]. */
    private fun gaps(from: Int, to: Int, have: Set<Int>): List<SkipRange> {
        val n = (to - from) and 0xFFFF
        if (n >= 0x8000) return emptyList() // [from] is ahead
        return ranges((0 until n).map { (from + it) and 0xFFFF }.filter { it !in have })
    }

    /** Tell the other end of [l] not to wait for these relSeqs of [sender] (§5). */
    private fun sendSkips(l: LinkState, sender: Int, ranges: List<SkipRange>, nowMs: Long) {
        for (part in ranges.chunked(Control.MAX_SKIP_RANGES)) sendOwn(l, Channels.CONTROL, Control.encode(Control.RelSkip(sender, part)), true, nowMs)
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

    private fun diag(event: String, detail: String) = listener.onDiagnostic(event, detail)

    private companion object {
        const val FIRST_RANDOM_ID = 0x0100
        const val MERGE_REJECTED_WAIT_MS = 30_000L
        const val HANDOVER_DRAIN_MS = 1_000L
        const val HANDOVER_MAX_MS = 3_000L
    }
}
