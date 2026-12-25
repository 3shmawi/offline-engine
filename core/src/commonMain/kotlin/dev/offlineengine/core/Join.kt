package dev.offlineengine.core

/**
 * Member side of the join handshake (wire protocol §6.1). Pure state machine: the caller
 * sends the frames it returns and feeds in received frames and the time.
 */
public class JoinClient(
    private val codec: FrameCodec,
    private val keys: RoomKeys,
    private val crypto: CryptoProvider,
    private val name: String,
    private val platform: Platform,
    private val capabilities: Int = 0,
    /** Set when rejoining a new host after a takeover (§6.2). */
    private val previousMemberId: Int? = null,
    /** Set by a host that brings its part of the room back: its members, itself included (§6.3). */
    private val groupSize: Int? = null,
) {
    public sealed class State {
        public object Idle : State()
        public object Joining : State()
        public data class Joined(val memberId: Int, val hostId: Int, val hostMicros: Long, val roster: Roster) : State()
        public data class Rejected(val reason: Int) : State()
        public object TimedOut : State()
    }

    public var state: State = State.Idle
        private set

    private val nonces = ArrayList<ByteArray>()
    private var startMs = 0L
    private var attempt = 0

    /** First JOIN_REQ frame. */
    public fun start(nowMs: Long): ByteArray {
        check(state == State.Idle) { "already started" }
        state = State.Joining
        startMs = nowMs
        attempt = 1
        return request()
    }

    /** Returns a retry frame when one is due (1 s, 3 s, 7 s), updates [state] on timeout (11 s). */
    public fun poll(nowMs: Long): ByteArray? {
        if (state != State.Joining) return null
        val elapsed = nowMs - startMs
        if (attempt < RETRY_AT_MS.size + 1 && elapsed >= RETRY_AT_MS[attempt - 1]) {
            attempt++
            return request()
        }
        if (elapsed >= TIMEOUT_MS) state = State.TimedOut
        return null
    }

    /** Feeds a received frame; returns true if it ended the handshake. */
    public fun onFrame(bytes: ByteArray): Boolean {
        if (state != State.Joining) return false
        val opened = codec.open(bytes, useJoinKey = true) as? Opened.Ok ?: return false
        if (opened.frame.channel != Channels.CONTROL) return false
        val msg = try {
            Control.decode(opened.frame.payload)
        } catch (e: MalformedException) {
            return false
        }
        when (msg) {
            is Control.JoinAck -> if (known(msg.nonce)) {
                state = State.Joined(msg.memberId, msg.hostId, msg.hostMicros, msg.roster)
                return true
            }
            is Control.JoinReject -> if (known(msg.nonce)) {
                state = State.Rejected(msg.reason)
                return true
            }
            else -> {}
        }
        return false
    }

    private fun known(n: ByteArray) = nonces.any { it.contentEquals(n) }

    private fun request(): ByteArray {
        val nonce = crypto.randomBytes(16)
        nonces += nonce
        val seq = Be.u32(crypto.randomBytes(4), 0).coerceAtLeast(1)
        val payload = Control.encode(Control.JoinReq(nonce, name, platform, capabilities, previousMemberId, groupSize))
        val frame = Frame(0, keys.roomTag, Frame.UNASSIGNED, 0, Channels.CONTROL, seq, payload)
        return codec.seal(frame, useJoinKey = true)
    }

    public companion object {
        internal val RETRY_AT_MS = longArrayOf(1_000, 3_000, 7_000)
        public const val TIMEOUT_MS: Long = 11_000
    }
}

/**
 * Host side of the join handshake (wire protocol §6.1). Assigns memberIds, remembers the
 * id given to each link (a repeated JOIN_REQ after a lost JOIN_ACK gets the same id), and
 * enforces capacity. Roster bookkeeping stays with the room; this class only answers.
 */
public class JoinServer(
    private val codec: FrameCodec,
    private val keys: RoomKeys,
    private val hostId: Int,
    private val seq: SeqCounter,
    private val capacity: Int = 8,
    /** First id handed to a new member. */
    firstNewId: Int = hostId + 1,
) {
    private val byLink = HashMap<String, Int>()
    private var nextId = firstNewId

    public sealed class Outcome {
        /** A member joined (or re-sent JOIN_REQ on the same link): send [reply] on that link. */
        public data class Accepted(
            val memberId: Int,
            val name: String,
            val platform: Platform,
            val isRetry: Boolean,
            val isRejoin: Boolean,
            val reply: ByteArray,
        ) : Outcome()
        public data class Rejected(val reason: Int, val reply: ByteArray) : Outcome()
        /** Not a valid JOIN_REQ for this room: drop silently. */
        public object Ignored : Outcome()
    }

    /**
     * Handles a frame received on [linkId] that may be a JOIN_REQ.
     * [memberCount] is the current roster size including the host;
     * [rosterWith] builds the roster as it will be once this member is in.
     */
    public fun handle(
        linkId: String,
        bytes: ByteArray,
        memberCount: Int,
        hostMicros: Long,
        rosterWith: (memberId: Int, name: String, platform: Platform) -> Roster,
        /** What to do with a rejoin (§6.2, §6.3). */
        onRejoin: (request: Control.JoinReq) -> Rejoin = { Rejoin.NEW_ID },
        /** True for an id that a member of this room has or had: never given to somebody else. */
        isUsed: (id: Int) -> Boolean = { false },
    ): Outcome {
        val opened = codec.open(bytes, useJoinKey = true) as? Opened.Ok ?: return Outcome.Ignored
        val f = opened.frame
        if (f.channel != Channels.CONTROL || f.sender != Frame.UNASSIGNED) return Outcome.Ignored
        val req = try {
            Control.decode(f.payload) as? Control.JoinReq
        } catch (e: MalformedException) {
            null
        } ?: return Outcome.Ignored

        val existing = byLink[linkId]
        val prev = req.previousMemberId
        val rejoin = if (existing == null && prev != null) onRejoin(req) else Rejoin.NEW_ID
        if (rejoin == Rejoin.IGNORE) return Outcome.Ignored
        if (rejoin == Rejoin.REFUSE) return rejected(req, Control.REJECT_OTHER)
        if (existing == null && memberCount + (req.groupSize ?: 1) > capacity) return rejected(req, Control.REJECT_FULL)
        val id = when {
            existing != null -> existing
            rejoin == Rejoin.SAME_ID -> prev!!
            else -> {
                while (isUsed(nextId)) nextId++
                nextId++
            }
        }
        byLink[linkId] = id
        check(id < Frame.UNASSIGNED) { "memberId space exhausted" }
        val ack = Control.JoinAck(req.nonce, id, hostId, hostMicros, rosterWith(id, req.name, req.platform))
        return Outcome.Accepted(id, req.name, req.platform, existing != null, rejoin == Rejoin.SAME_ID, reply(ack))
    }

    public enum class Rejoin { SAME_ID, NEW_ID, IGNORE, REFUSE }

    private fun rejected(req: Control.JoinReq, reason: Int) =
        Outcome.Rejected(reason, reply(Control.JoinReject(req.nonce, reason)))

    /** Forget a link (it closed); its memberId is not reused. */
    public fun forgetLink(linkId: String) {
        byLink.remove(linkId)
    }

    private fun reply(m: Control): ByteArray {
        val frame = Frame(0, keys.roomTag, hostId, 0, Channels.CONTROL, seq.next(), Control.encode(m))
        return codec.seal(frame, useJoinKey = true)
    }
}
