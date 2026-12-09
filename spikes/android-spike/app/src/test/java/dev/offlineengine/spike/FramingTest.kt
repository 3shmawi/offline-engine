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

    @Test
    fun `batch packs frames up to the limit and keeps the stream identical`() {
        val frames = (1..10).map { Framing.frame(ByteArray(70) { b -> it.toByte() }) } // 72 bytes each
        val chunks = Framing.batch(frames, maxBytes = 512)
        assertEquals("7 frames fit in 512, then 3", listOf(504, 216), chunks.map { it.size })
        val decoder = FrameDecoder()
        val decoded = chunks.flatMap { decoder.push(it) }
        assertEquals(10, decoded.size)
        decoded.forEachIndexed { i, p -> assertArrayEquals(ByteArray(70) { (i + 1).toByte() }, p) }
    }

    @Test
    fun `an oversized frame is written alone`() {
        val big = Framing.frame(ByteArray(600))
        val small = Framing.frame(ByteArray(10))
        assertEquals(listOf(602, 12), Framing.batch(listOf(big, small), 512).map { it.size })
        assertEquals(emptyList<ByteArray>(), Framing.batch(emptyList(), 512))
    }
}
