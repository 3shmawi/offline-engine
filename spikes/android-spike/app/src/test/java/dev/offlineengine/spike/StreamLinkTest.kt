package dev.offlineengine.spike

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class StreamLinkTest {
    /** Records each write() call separately, like SDUs on an L2CAP socket. */
    private class RecordingOutput : java.io.OutputStream() {
        val writes = java.util.Collections.synchronizedList(ArrayList<ByteArray>())
        val gate = CountDownLatch(1)
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            gate.await(5, TimeUnit.SECONDS) // hold the writer until the test has queued a burst
            writes += b.copyOfRange(off, off + len)
        }
    }

    private object NeverInput : InputStream() {
        override fun read(): Int {
            Thread.sleep(60_000)
            return -1
        }
    }

    @Test
    fun `queued frames go out in few large writes and decode unchanged`() {
        val out = RecordingOutput()
        val link = StreamLink("t", NeverInput, out, Closeable {}, { _, _ -> }, { _, _ -> }, maxWriteBytes = 512)
        val packets = (1..30).map { i -> Packet(Packet.DATA, 1, i, 0, Packet.padFor(70)).encode() }
        link.send(packets[0])
        Thread.sleep(100) // writer has taken packet 1 and is blocked in write
        packets.drop(1).forEach(link::send) // 29 more wait in the queue
        out.gate.countDown()
        val deadline = System.currentTimeMillis() + 5_000
        while (link.framesSent.get() < 30 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        link.close()

        assertEquals(30L, link.framesSent.get())
        assertTrue("expected batching, got ${out.writes.size} writes", out.writes.size <= 6)
        val decoder = FrameDecoder()
        val decoded = out.writes.flatMap { decoder.push(it) }.map { Packet.decode(it).seq }
        assertEquals((1..30).toList(), decoded)
        assertTrue(out.writes.all { it.size <= 512 })
    }

    @Test
    fun `steady traffic is batched even when the output never blocks`() {
        val out = RecordingOutput().apply { gate.countDown() }
        val link = StreamLink("t", NeverInput, out, Closeable {}, { _, _ -> }, { _, _ -> }, writeIntervalMs = 40)
        // 100 frames/s: 50 voice packets plus 50 echoes, as on the host.
        repeat(100) { i ->
            link.send(Packet(Packet.DATA, 1, i, 0, Packet.padFor(70)).encode())
            Thread.sleep(10)
        }
        val deadline = System.currentTimeMillis() + 5_000
        while (link.framesSent.get() < 100 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        link.close()

        assertEquals(100L, link.framesSent.get())
        assertEquals(0L, link.drops.get())
        assertTrue("expected ~25 writes/s, got ${out.writes.size}", out.writes.size <= 50)
        val decoder = FrameDecoder()
        assertEquals((0 until 100).toList(), out.writes.flatMap { decoder.push(it) }.map { Packet.decode(it).seq })
    }
}
