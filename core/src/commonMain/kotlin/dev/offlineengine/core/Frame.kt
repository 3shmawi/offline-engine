package dev.offlineengine.core

/** On-air channels (wire protocol §5). */
public object Channels {
    public const val CONTROL: Int = 0
    public const val DATA_RELIABLE: Int = 1
    public const val DATA_UNRELIABLE: Int = 2
    public const val VOICE: Int = 3
    public const val SHARED_AUDIO: Int = 4
}

/** A decrypted frame (wire protocol §4). [seq] is an unsigned 32-bit value held in a Long. */
public data class Frame(
    val flags: Int,
    val roomTag: Long,
    val sender: Int,
    val epoch: Int,
    val channel: Int,
    val seq: Long,
    val payload: ByteArray,
) {
    val ackRequested: Boolean get() = flags and FLAG_ACK_REQUESTED != 0

    override fun equals(other: Any?): Boolean = other is Frame && flags == other.flags && roomTag == other.roomTag &&
        sender == other.sender && epoch == other.epoch && channel == other.channel && seq == other.seq &&
        payload.contentEquals(other.payload)

    override fun hashCode(): Int = ((sender * 31 + channel) * 31 + seq.hashCode()) * 31 + payload.contentHashCode()

    public companion object {
        public const val FLAG_ACK_REQUESTED: Int = 0x01
        public const val UNASSIGNED: Int = 0xFFFF
    }
}

/** Why an incoming frame was dropped. Drops are silent on the wire and counted in diagnostics. */
public enum class DropReason { SHORT, MAGIC, VERSION, FLAGS, ROOM_TAG, UNASSIGNED_SENDER, AEAD }

/** Result of [FrameCodec.open]. */
public sealed class Opened {
    public data class Ok(val frame: Frame) : Opened()
    public data class Dropped(val reason: DropReason) : Opened()
}

/** Seals and opens wire protocol v2 frames. Thread-safe after construction (keys are derived lazily but idempotently). */
public class FrameCodec(private val keys: RoomKeys, private val crypto: CryptoProvider) {
    public fun seal(frame: Frame, useJoinKey: Boolean = false): ByteArray {
        require(frame.channel in 0..255 && frame.epoch in 0..255 && frame.sender in 0..0xFFFF)
        require(frame.seq in 0..0xFFFFFFFFL)
        val header = header(frame)
        val key = if (useJoinKey) keys.joinKey else keys.senderKey(frame.sender, frame.epoch)
        return header + crypto.chachaSeal(key, nonce(frame.epoch, frame.sender, frame.seq), frame.payload, header)
    }

    public fun open(data: ByteArray, useJoinKey: Boolean = false): Opened {
        if (data.size < OVERHEAD) return Opened.Dropped(DropReason.SHORT)
        if (data[0] != MAGIC_0 || data[1] != MAGIC_1) return Opened.Dropped(DropReason.MAGIC)
        if (data[2].toInt() != VERSION) return Opened.Dropped(DropReason.VERSION)
        val flags = data[3].toInt() and 0xFF
        if (flags and Frame.FLAG_ACK_REQUESTED.inv() != 0) return Opened.Dropped(DropReason.FLAGS)
        val tag = Be.u32(data, 4)
        if (tag != keys.roomTag) return Opened.Dropped(DropReason.ROOM_TAG)
        val sender = Be.u16(data, 8)
        if (sender == Frame.UNASSIGNED && !useJoinKey) return Opened.Dropped(DropReason.UNASSIGNED_SENDER)
        val epoch = data[10].toInt() and 0xFF
        val channel = data[11].toInt() and 0xFF
        val seq = Be.u32(data, 12)
        val key = if (useJoinKey) keys.joinKey else keys.senderKey(sender, epoch)
        val header = data.copyOfRange(0, HEADER_SIZE)
        val plain = crypto.chachaOpen(key, nonce(epoch, sender, seq), data.copyOfRange(HEADER_SIZE, data.size), header)
            ?: return Opened.Dropped(DropReason.AEAD)
        return Opened.Ok(Frame(flags, tag, sender, epoch, channel, seq, plain))
    }

    /** [open] for callers without sealed-class support (Swift/Objective-C): the frame, or null if dropped. */
    public fun openOrNull(data: ByteArray, useJoinKey: Boolean): Frame? = (open(data, useJoinKey) as? Opened.Ok)?.frame

    public companion object {
        public const val VERSION: Int = 2
        public const val HEADER_SIZE: Int = 16
        public const val TAG_SIZE: Int = 16
        public const val OVERHEAD: Int = HEADER_SIZE + TAG_SIZE
        private const val MAGIC_0: Byte = 0x4F
        private const val MAGIC_1: Byte = 0x45

        internal fun header(f: Frame): ByteArray {
            val h = ByteArray(HEADER_SIZE)
            h[0] = MAGIC_0
            h[1] = MAGIC_1
            h[2] = VERSION.toByte()
            h[3] = f.flags.toByte()
            Be.putU32(h, 4, f.roomTag)
            Be.putU16(h, 8, f.sender)
            h[10] = f.epoch.toByte()
            h[11] = f.channel.toByte()
            Be.putU32(h, 12, f.seq)
            return h
        }

        /** 12-byte nonce: u8 epoch ‖ u16 sender ‖ 0x00 ‖ u32 seq ‖ 0x00000000. */
        public fun nonce(epoch: Int, sender: Int, seq: Long): ByteArray {
            val n = ByteArray(12)
            n[0] = epoch.toByte()
            Be.putU16(n, 1, sender)
            Be.putU32(n, 4, seq)
            return n
        }
    }
}
