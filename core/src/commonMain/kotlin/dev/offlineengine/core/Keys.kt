package dev.offlineengine.core

import kotlin.concurrent.Volatile

/** Key schedule (wire protocol §3): everything derives from the room key, salt = roomId. */
public class RoomKeys(
    public val roomId: ByteArray,
    roomKey: ByteArray,
    private val crypto: CryptoProvider,
) {
    init {
        require(roomId.size == 16) { "roomId must be 16 bytes" }
        require(roomKey.size == 32) { "roomKey must be 32 bytes" }
    }

    private val roomKey = roomKey.copyOf()

    /** Cleartext 4-byte room selector (u32, carried in frame headers and discovery). */
    public val roomTag: Long = Be.u32(derive("oe2 tag".encodeToByteArray(), 4), 0)

    public val joinKey: ByteArray = derive("oe2 join".encodeToByteArray(), 32)

    // Copy-on-write cache: readers never lock; a race only computes the same key twice.
    @Volatile private var senderKeys: Map<Int, ByteArray> = emptyMap()

    /** AEAD key for frames originated by [member] in [epoch]. Cached; safe from any thread. */
    public fun senderKey(member: Int, epoch: Int = 0): ByteArray {
        val id = (member shl 8) or epoch
        senderKeys[id]?.let { return it }
        val info = "oe2 sender".encodeToByteArray() + byteArrayOf((member ushr 8).toByte(), member.toByte(), epoch.toByte())
        val key = derive(info, 32)
        senderKeys = senderKeys + (id to key)
        return key
    }

    private fun derive(info: ByteArray, length: Int) = Hkdf.derive(crypto, roomKey, roomId, info, length)
}
