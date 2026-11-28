package dev.offlineengine.spike

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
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
) : Link {
    private val queue = ArrayBlockingQueue<ByteArray>(QUEUE_CAPACITY)
    private val open = AtomicBoolean(true)
    val drops = AtomicLong()

    private val writer = thread(name = "tx-$id", isDaemon = true) {
        try {
            while (open.get()) Framing.write(output, queue.take())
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
    }
}
