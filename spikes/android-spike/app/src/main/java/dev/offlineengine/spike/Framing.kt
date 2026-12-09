package dev.offlineengine.spike

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * u16 big-endian length-prefixed framing for stream transports (BLE L2CAP).
 * iOS exposes L2CAP channels as byte streams, so both platforms frame packets.
 */
object Framing {
    const val MAX_FRAME = 0xFFFF

    fun frame(payload: ByteArray): ByteArray {
        require(payload.size <= MAX_FRAME) { "frame too large" }
        val out = ByteArray(2 + payload.size)
        out[0] = (payload.size ushr 8).toByte()
        out[1] = payload.size.toByte()
        payload.copyInto(out, 2)
        return out
    }

    fun write(out: OutputStream, payload: ByteArray) {
        out.write(frame(payload))
        out.flush()
    }

    /**
     * Packs already-framed packets into as few writes as possible, each at most [maxBytes]
     * (a single frame larger than that is written alone). Fewer, fuller writes cost far less
     * than one Bluetooth SDU per 70-byte packet: the first real Android→iPhone test saturated
     * at ~35 packets/s writing them one by one. Receivers read a byte stream, so batching
     * changes nothing on the wire format.
     */
    fun batch(frames: List<ByteArray>, maxBytes: Int): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var cur = java.io.ByteArrayOutputStream()
        for (f in frames) {
            if (cur.size() > 0 && cur.size() + f.size > maxBytes) {
                out += cur.toByteArray()
                cur = java.io.ByteArrayOutputStream()
            }
            cur.write(f)
        }
        if (cur.size() > 0) out += cur.toByteArray()
        return out
    }

    /** Blocks until one full frame is read. Throws [EOFException] when the stream ends. */
    fun read(input: InputStream): ByteArray {
        val data = if (input is DataInputStream) input else DataInputStream(input)
        val hi = data.read()
        val lo = data.read()
        if (hi < 0 || lo < 0) throw EOFException()
        val len = (hi shl 8) or lo
        val buf = ByteArray(len)
        data.readFully(buf)
        return buf
    }
}

/**
 * Incremental decoder for callers that receive arbitrary chunks (used by tests and by
 * transports that can't block on a stream).
 */
class FrameDecoder {
    private var buf = ByteArray(0)

    fun push(chunk: ByteArray, length: Int = chunk.size): List<ByteArray> {
        buf += chunk.copyOf(length)
        val frames = mutableListOf<ByteArray>()
        var pos = 0
        while (buf.size - pos >= 2) {
            val len = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
            if (buf.size - pos - 2 < len) break
            frames += buf.copyOfRange(pos + 2, pos + 2 + len)
            pos += 2 + len
        }
        buf = buf.copyOfRange(pos, buf.size)
        return frames
    }
}
