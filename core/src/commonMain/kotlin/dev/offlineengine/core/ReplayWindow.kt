package dev.offlineengine.core

/**
 * Replay protection per (sender, epoch) (wire protocol §8): the highest seq seen plus which of
 * the [SIZE] seqs below it were seen. A seq within SIZE of the highest is judged exactly;
 * anything older is [Result.TOO_OLD]. Not thread-safe; owned by one receiver.
 */
public class ReplayWindow {
    public enum class Result { NEW, DUPLICATE, TOO_OLD }

    private var highest = 0L
    // Ring of RING bits indexed by seq mod RING; RING > SIZE so the whole window fits.
    private val bits = LongArray(RING / 64)

    public fun check(seq: Long): Result = judge(seq, update = false)

    /** Judges [seq] and records it if new. */
    public fun checkAndUpdate(seq: Long): Result = judge(seq, update = true)

    private fun judge(seq: Long, update: Boolean): Result {
        if (seq <= 0L || seq > 0xFFFFFFFFL) return Result.TOO_OLD
        if (seq > highest) {
            if (update) {
                val shift = seq - highest
                if (shift >= RING) {
                    bits.fill(0)
                } else {
                    var s = highest + 1
                    while (s < seq) { clear(s); s++ }
                }
                highest = seq
                set(seq)
            }
            return Result.NEW
        }
        val diff = highest - seq
        if (diff > SIZE) return Result.TOO_OLD
        if (isSet(seq)) return Result.DUPLICATE
        if (update) set(seq)
        return Result.NEW
    }

    private fun idx(seq: Long) = (seq % RING).toInt()
    private fun isSet(seq: Long) = bits[idx(seq) ushr 6] and (1L shl (idx(seq) and 63)) != 0L
    private fun set(seq: Long) { bits[idx(seq) ushr 6] = bits[idx(seq) ushr 6] or (1L shl (idx(seq) and 63)) }
    private fun clear(seq: Long) { bits[idx(seq) ushr 6] = bits[idx(seq) ushr 6] and (1L shl (idx(seq) and 63)).inv() }

    public companion object {
        public const val SIZE: Int = 1024
        private const val RING = 2048
    }
}
