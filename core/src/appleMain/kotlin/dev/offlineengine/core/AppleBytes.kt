package dev.offlineengine.core

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/**
 * Fast ByteArray ↔ NSData conversion for Swift callers (the Swift CryptoKit provider moves
 * every frame through here). Swift sees it as `AppleBytes.shared`.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
public object AppleBytes {
    public fun toData(bytes: ByteArray): NSData =
        if (bytes.isEmpty()) NSData() else bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }

    public fun fromData(data: NSData): ByteArray {
        val size = data.length.toInt()
        val out = ByteArray(size)
        if (size > 0) out.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        return out
    }
}
