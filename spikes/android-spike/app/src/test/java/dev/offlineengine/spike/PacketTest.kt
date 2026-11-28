package dev.offlineengine.spike

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class PacketTest {
    private val vectors = JSONObject(File(System.getProperty("vectors.dir"), "packets.json").readText())

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun `encodes and decodes every valid vector`() {
        val valid = vectors.getJSONArray("valid")
        for (i in 0 until valid.length()) {
            val v = valid.getJSONObject(i)
            val p = Packet(
                type = v.getInt("type"),
                origin = v.getLong("origin").toInt(),
                seq = v.getLong("seq").toInt(),
                sentMicros = v.getLong("sentMicros"),
                padLen = v.getInt("padLen"),
            )
            val bytes = hex(v.getString("hex"))
            assertArrayEquals(v.getString("name"), bytes, p.encode())
            assertEquals(v.getString("name"), p, Packet.decode(bytes))
        }
    }

    @Test
    fun `rejects every invalid vector`() {
        val invalid = vectors.getJSONArray("invalid")
        for (i in 0 until invalid.length()) {
            val v = invalid.getJSONObject(i)
            try {
                Packet.decode(hex(v.getString("hex")))
                fail("accepted ${v.getString("name")}")
            } catch (expected: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `default packet is 70 bytes and echo keeps identity`() {
        val p = Packet(Packet.DATA, 7, 9, 123, Packet.padFor(70))
        assertEquals(70, p.encode().size)
        val e = p.toEcho()
        assertEquals(Packet.ECHO, e.type)
        assertEquals(Triple(7, 9, 123L), Triple(e.origin, e.seq, e.sentMicros))
        assertEquals(Packet.HEADER_SIZE, e.encode().size)
    }

    @Test
    fun `decode honours explicit length`() {
        val bytes = Packet(Packet.DATA, 1, 2, 3).encode() + ByteArray(10)
        assertEquals(2, Packet.decode(bytes, Packet.HEADER_SIZE).seq)
    }
}
