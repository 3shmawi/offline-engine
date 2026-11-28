package dev.offlineengine.spike

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException

class FramingTest {
    @Test
    fun `stream round trip`() {
        val out = ByteArrayOutputStream()
        val a = byteArrayOf(1, 2, 3)
        val b = ByteArray(300) { it.toByte() }
        Framing.write(out, a)
        Framing.write(out, b)
        val input = ByteArrayInputStream(out.toByteArray())
        assertArrayEquals(a, Framing.read(input))
        assertArrayEquals(b, Framing.read(input))
    }

    @Test(expected = EOFException::class)
    fun `read at end of stream throws EOF`() {
        Framing.read(ByteArrayInputStream(ByteArray(0)))
    }

    @Test
    fun `decoder reassembles frames split across chunks`() {
        val stream = Framing.frame(byteArrayOf(9, 8)) + Framing.frame(ByteArray(5) { 7 })
        val d = FrameDecoder()
        val got = mutableListOf<ByteArray>()
        for (byte in stream) got += d.push(byteArrayOf(byte))
        assertEquals(2, got.size)
        assertArrayEquals(byteArrayOf(9, 8), got[0])
        assertArrayEquals(ByteArray(5) { 7 }, got[1])
    }

    @Test
    fun `big-endian length prefix`() {
        val f = Framing.frame(ByteArray(258))
        assertEquals(1, f[0].toInt())
        assertEquals(2, f[1].toInt())
    }
}
