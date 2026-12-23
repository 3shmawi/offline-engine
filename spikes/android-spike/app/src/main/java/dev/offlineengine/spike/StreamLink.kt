package dev.offlineengine.spike

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * A framed link over a byte stream (BLE L2CAP socket). Sends go through a small bounded
 * queue drained by a writer thread, so a slow link drops packets instead of stalling the
 * host's forwarding to everyone else (voice semantics).
 */
class StreamLink(
    override val id: String,
    private val input: InputStream,
    private val output: OutputStream,
    private val resource: Closeable,
    private val onPacket: (StreamLink, ByteArray) -> Unit,
    private val onClosed: (StreamLink, String) -> Unit,
    /** Largest single write; BLE: BluetoothSocket.maxTransmitPacketSize. */
    private val maxWriteBytes: Int = DEFAULT_MAX_WRITE,
    /**
     * Minimum time between write bursts, so frames are batched *before* the Bluetooth stack
     * backs up. Batching only when write() blocks is too late: by then ~25 kB (over 5 s of
     * voice) sits in the stack's buffer and never drains (evidence 2026-12-23).
     */
    private val writeIntervalMs: Long = 0,
) : Link {
    private val queue = ArrayBlockingQueue<ByteArray>(QUEUE_CAPACITY)
    private val open = AtomicBoolean(true)
    val drops = AtomicLong()
    /** Write calls made and frames sent, to see the batching at work in diagnostics. */
    val writes = AtomicLong()
    val framesSent = AtomicLong()

    private val writer = thread(name = "tx-$id", isDaemon = true) {
        try {
            val pending = ArrayList<ByteArray>(QUEUE_CAPACITY)
            var lastWriteNs = System.nanoTime() - writeIntervalMs * 1_000_000
            while (open.get()) {
                pending.clear()
                pending += queue.take() // wait for the first frame…
                val waitNs = writeIntervalMs * 1_000_000 - (System.nanoTime() - lastWriteNs)
                if (waitNs > 0) TimeUnit.NANOSECONDS.sleep(waitNs)
                lastWriteNs = System.nanoTime()
                queue.drainTo(pending) // …then take everything else already waiting
                val frames = pending.map(Framing::frame)
                for (chunk in Framing.batch(frames, maxWriteBytes)) {
                    output.write(chunk)
                    writes.incrementAndGet()
                }
                output.flush()
                framesSent.addAndGet(frames.size.toLong())
            }
        } catch (e: InterruptedException) {
            // closing
        } catch (e: Exception) {
            close("write: ${e.message}")
        }
    }

    private val reader = thread(name = "rx-$id", isDaemon = true) {
        try {
            while (open.get()) onPacket(this, Framing.read(input))
        } catch (e: Exception) {
            close("read: ${e.javaClass.simpleName} ${e.message ?: ""}".trim())
        }
    }

    override fun send(packet: ByteArray) {
        if (!open.get()) return
        if (!queue.offer(packet)) drops.incrementAndGet()
    }

    fun close(reason: String = "closed") {
        if (!open.compareAndSet(true, false)) return
        writer.interrupt()
        runCatching { resource.close() }
        onClosed(this, reason)
    }

    companion object {
        /** ~1 s of voice at 50 packets/s. */
        const val QUEUE_CAPACITY = 50
        const val DEFAULT_MAX_WRITE = 512
        /** At most 25 write bursts/s; adds up to 40 ms (20 ms on average) one way. */
        const val BLE_WRITE_INTERVAL_MS = 40L
    }
}
