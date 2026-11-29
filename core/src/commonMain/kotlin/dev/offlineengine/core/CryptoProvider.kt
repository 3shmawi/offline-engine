package dev.offlineengine.core

/**
 * Platform crypto the core needs (ADR 0003). The core never implements primitives itself.
 *
 * - JVM/Android: [dev.offlineengine.core.JvmCrypto] (javax.crypto).
 * - iOS: implemented in Swift with CryptoKit by the iOS SDK.
 */
public interface CryptoProvider {
    /** HMAC-SHA256(key, data), 32 bytes. */
    public fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray

    /** ChaCha20-Poly1305 (RFC 8439) encryption: returns ciphertext ‖ 16-byte tag. */
    public fun chachaSeal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray

    /** Decrypts ciphertext ‖ tag. Returns null when authentication fails. */
    public fun chachaOpen(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray?

    /** [size] bytes from a cryptographically secure random source. */
    public fun randomBytes(size: Int): ByteArray
}
