package dev.offlineengine.core

/** Thrown by [Control.decode] for a malformed control payload; the frame is dropped and counted. */
public class MalformedException(message: String) : Exception(message)

public enum class Platform(public val code: Int) {
    ANDROID(1), IOS(2), OTHER(0);

    public companion object {
        public fun of(code: Int): Platform = entries.firstOrNull { it.code == code } ?: OTHER
    }
}

/** [nextRelSeq]: the host's next expected channel-1 relSeq from this member (wire protocol §5). */
public data class Member(val memberId: Int, val platform: Platform, val isHost: Boolean, val name: String, val nextRelSeq: Int = 1)

/** Room roster plus the host successor list (wire protocol §6, §6.2). */
public data class Roster(val members: List<Member>, val successors: List<Int>)

public data class AckEntry(val sender: Int, val seq: Long)

/** [count] (1 to 16,384) relSeqs starting at [first], modulo 2^16. */
public data class SkipRange(val first: Int, val count: Int)

/** Control messages on channel 0 (wire protocol §6). */
public sealed class Control {
    /**
     * [previousMemberId] non-null = rejoin (capabilities bit 15, §6.2).
     * [hostMembers] non-null = a host offers to join with its members (bit 14, §6.3); needs [previousMemberId].
     */
    public class JoinReq(
        public val nonce: ByteArray,
        public val name: String,
        public val platform: Platform,
        capabilities: Int,
        public val previousMemberId: Int? = null,
        public val hostMembers: Int? = null,
    ) : Control() {
        init {
            require(hostMembers == null || previousMemberId != null) { "a host offer carries the host's memberId" }
        }

        public val capabilities: Int = (capabilities and (CAP_REJOIN or CAP_HOST).inv()) or
            (if (previousMemberId != null) CAP_REJOIN else 0) or (if (hostMembers != null) CAP_HOST else 0)
    }
    public class JoinAck(public val nonce: ByteArray, public val memberId: Int, public val hostId: Int, public val hostMicros: Long, public val roster: Roster) : Control()
    public class JoinReject(public val nonce: ByteArray, public val reason: Int) : Control()
    public data class RosterUpdate(val rosterVersion: Long, val roster: Roster) : Control()
    public data class Leave(val memberId: Int, val reason: Int) : Control()
    public data class Ping(val pingId: Long, val micros: Long) : Control()
    public data class Pong(val pingId: Long, val echoedMicros: Long) : Control()
    public data class Ack(val entries: List<AckEntry>) : Control()
    public data class HostHandover(val newHostId: Int, val rosterVersion: Long) : Control()

    /** These relSeqs of [sender] will never arrive (§5): don't wait for them. */
    public data class RelSkip(val sender: Int, val ranges: List<SkipRange>) : Control()

    public companion object {
        public const val JOIN_REQ: Int = 1
        public const val JOIN_ACK: Int = 2
        public const val JOIN_REJECT: Int = 3
        public const val ROSTER: Int = 4
        public const val LEAVE: Int = 5
        public const val PING: Int = 6
        public const val PONG: Int = 7
        public const val ACK: Int = 8
        public const val HOST_HANDOVER: Int = 9
        public const val REL_SKIP: Int = 10
        public const val MAX_ACK_ENTRIES: Int = 32
        public const val MAX_SKIP_RANGES: Int = 100
        public const val MAX_SKIP_COUNT: Int = 0x4000
        public const val CAP_REJOIN: Int = 0x8000
        public const val CAP_HOST: Int = 0x4000

        public const val REJECT_FULL: Int = 1
        public const val REJECT_VERSION: Int = 2
        public const val REJECT_OTHER: Int = 3

        public fun encode(m: Control): ByteArray {
            val w = Writer()
            when (m) {
                is JoinReq -> {
                    w.u8(JOIN_REQ).nonce(m.nonce).str(m.name).u8(m.platform.code).u16(m.capabilities)
                    m.previousMemberId?.let { w.u16(it) }
                    m.hostMembers?.let { w.u8(it) }
                }
                is JoinAck -> w.u8(JOIN_ACK).nonce(m.nonce).u16(m.memberId).u16(m.hostId).u64(m.hostMicros).roster(m.roster)
                is JoinReject -> w.u8(JOIN_REJECT).nonce(m.nonce).u8(m.reason)
                is RosterUpdate -> w.u8(ROSTER).u32(m.rosterVersion).roster(m.roster)
                is Leave -> w.u8(LEAVE).u16(m.memberId).u8(m.reason)
                is Ping -> w.u8(PING).u32(m.pingId).u64(m.micros)
                is Pong -> w.u8(PONG).u32(m.pingId).u64(m.echoedMicros)
                is Ack -> {
                    require(m.entries.size <= MAX_ACK_ENTRIES) { "at most $MAX_ACK_ENTRIES ACK entries" }
                    w.u8(ACK).u8(m.entries.size)
                    m.entries.forEach { w.u16(it.sender).u32(it.seq) }
                }
                is HostHandover -> w.u8(HOST_HANDOVER).u16(m.newHostId).u32(m.rosterVersion)
                is RelSkip -> {
                    require(m.ranges.size <= MAX_SKIP_RANGES) { "at most $MAX_SKIP_RANGES skip ranges" }
                    w.u8(REL_SKIP).u16(m.sender).u8(m.ranges.size)
                    m.ranges.forEach { w.u16(it.first).u16(it.count) }
                }
            }
            return w.bytes()
        }

        /** Decodes a control payload. Returns null for an unknown type (ignored per §10). */
        public fun decode(b: ByteArray): Control? {
            val r = Reader(b)
            return when (r.u8()) {
                JOIN_REQ -> {
                    val nonce = r.take(16)
                    val name = r.str()
                    val platform = Platform.of(r.u8())
                    val caps = r.u16()
                    if (caps and CAP_HOST != 0 && caps and CAP_REJOIN == 0) throw MalformedException("host offer without a memberId")
                    JoinReq(nonce, name, platform, caps, if (caps and CAP_REJOIN != 0) r.u16() else null, if (caps and CAP_HOST != 0) r.u8() else null)
                }
                JOIN_ACK -> JoinAck(r.take(16), r.u16(), r.u16(), r.u64(), r.roster())
                JOIN_REJECT -> JoinReject(r.take(16), r.u8())
                ROSTER -> RosterUpdate(r.u32(), r.roster())
                LEAVE -> Leave(r.u16(), r.u8())
                PING -> Ping(r.u32(), r.u64())
                PONG -> Pong(r.u32(), r.u64())
                ACK -> {
                    val n = r.u8()
                    if (n > MAX_ACK_ENTRIES) throw MalformedException("too many ACK entries")
                    Ack(List(n) { AckEntry(r.u16(), r.u32()) })
                }
                HOST_HANDOVER -> HostHandover(r.u16(), r.u32())
                REL_SKIP -> {
                    val sender = r.u16()
                    val n = r.u8()
                    if (n > MAX_SKIP_RANGES) throw MalformedException("too many skip ranges")
                    val ranges = List(n) { SkipRange(r.u16(), r.u16()) }
                    if (ranges.any { it.count !in 1..MAX_SKIP_COUNT }) throw MalformedException("bad skip range")
                    RelSkip(sender, ranges)
                }
                else -> null
            }
        }
    }

    private class Writer {
        private val out = ArrayList<Byte>()
        fun u8(v: Int) = apply { out += v.toByte() }
        fun u16(v: Int) = apply { u8(v ushr 8); u8(v) }
        fun u32(v: Long) = apply { for (s in 24 downTo 0 step 8) out += (v ushr s).toByte() }
        fun u64(v: Long) = apply { for (s in 56 downTo 0 step 8) out += (v ushr s).toByte() }
        fun nonce(n: ByteArray) = apply { require(n.size == 16) { "nonce must be 16 bytes" }; n.forEach { out += it } }
        fun str(s: String) = apply {
            val b = s.encodeToByteArray()
            require(b.size <= 255) { "string longer than 255 bytes" }
            u8(b.size)
            b.forEach { out += it }
        }
        fun roster(r: Roster) = apply {
            u8(r.members.size)
            r.members.forEach { u16(it.memberId).u8(it.platform.code).u8(if (it.isHost) 1 else 0).u16(it.nextRelSeq).str(it.name) }
            u8(r.successors.size)
            r.successors.forEach { u16(it) }
        }
        fun bytes() = out.toByteArray()
    }

    private class Reader(private val b: ByteArray) {
        private var i = 0
        fun take(n: Int): ByteArray {
            if (i + n > b.size) throw MalformedException("truncated")
            return b.copyOfRange(i, i + n).also { i += n }
        }
        fun u8(): Int = take(1)[0].toInt() and 0xFF
        fun u16(): Int = Be.u16(take(2), 0)
        fun u32(): Long = Be.u32(take(4), 0)
        fun u64(): Long {
            val t = take(8)
            var v = 0L
            for (x in t) v = (v shl 8) or (x.toLong() and 0xFF)
            return v
        }
        fun str(): String = try {
            take(u8()).decodeToString(throwOnInvalidSequence = true)
        } catch (e: CharacterCodingException) {
            throw MalformedException("invalid UTF-8")
        }
        fun roster(): Roster {
            val members = List(u8()) {
                val id = u16()
                val platform = Platform.of(u8())
                val isHost = u8() and 1 == 1
                val next = u16()
                Member(id, platform, isHost, str(), next)
            }
            return Roster(members, List(u8()) { u16() })
        }
    }
}
