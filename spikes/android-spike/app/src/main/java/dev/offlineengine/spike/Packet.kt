package dev.offlineengine.spike

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Stage 1 probe packet. Wire format: spikes/PROTOCOL.md. */
data class Packet(
    val type: Int,
    val origin: Int,
    val seq: Int,
    val sentMicros: Long,
    val padLen: Int = 0,
) {
    fun encode(): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE + padLen).order(ByteOrder.BIG_ENDIAN)
        buf.put(MAGIC_0).put(MAGIC_1).put(VERSION.toByte()).put(type.toByte())
        buf.putInt(origin).putInt(seq).putLong(sentMicros).putShort(padLen.toShort())
        // Padding bytes are already zero.
        return buf.array()
    }

    /** ECHO reply for this packet: same origin, seq and timestamp, no padding needed. */
    fun toEcho(): Packet = copy(type = ECHO, padLen = 0)

    companion object {
        const val HEADER_SIZE = 22
        const val VERSION = 1
        const val DATA = 1
        const val ECHO = 2
        const val HELLO = 3
        private const val MAGIC_0: Byte = 0x4F
        private const val MAGIC_1: Byte = 0x45

        /** Decodes [bytes] (offset 0, [length] bytes). Throws [IllegalArgumentException] if invalid. */
        fun decode(bytes: ByteArray, length: Int = bytes.size): Packet {
            require(length >= HEADER_SIZE) { "too short" }
            val buf = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.BIG_ENDIAN)
            require(buf.get() == MAGIC_0 && buf.get() == MAGIC_1) { "bad magic" }
            require(buf.get().toInt() == VERSION) { "bad version" }
            val type = buf.get().toInt() and 0xFF
            require(type == DATA || type == ECHO || type == HELLO) { "unknown type" }
            val origin = buf.int
            val seq = buf.int
            val sent = buf.long
            val pad = buf.short.toInt() and 0xFFFF
            require(length >= HEADER_SIZE + pad) { "padding truncated" }
            return Packet(type, origin, seq, sent, pad)
        }

        /** Padding needed so the encoded packet is [totalSize] bytes. */
        fun padFor(totalSize: Int): Int = (totalSize - HEADER_SIZE).coerceIn(0, 0xFFFF)
    }
}
