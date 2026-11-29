package dev.offlineengine.core

/**
 * Replay protection per (sender, epoch) (wire protocol §8): the highest seq seen plus a
 * 64-bit bitmap of the 64 seqs below it. Not thread-safe; owned by one receiver.
 */
public class ReplayWindow {
    private var highest = 0L
    private var bitmap = 0UL // bit i set = (highest - 1 - i) already seen

    /** Returns true (and records it) if [seq] is new and inside the window; false = drop. */
    public fun checkAndUpdate(seq: Long): Boolean {
        if (seq <= 0L || seq > 0xFFFFFFFFL) return false
        if (seq > highest) {
            val shift = seq - highest
            bitmap = when {
                highest == 0L -> 0UL
                shift <= SIZE -> {
                    val shifted = if (shift >= 64) 0UL else bitmap shl shift.toInt()
                    shifted or (1UL shl (shift - 1).toInt())
                }
                else -> 0UL
            }
            highest = seq
            return true
        }
        val diff = highest - seq
        if (diff == 0L || diff > SIZE) return false
        val bit = 1UL shl (diff - 1).toInt()
        if (bitmap and bit != 0UL) return false
        bitmap = bitmap or bit
        return true
    }

    public companion object {
        public const val SIZE: Int = 64
    }
}
