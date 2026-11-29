package dev.offlineengine.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

internal fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

class JvmCryptoTest {
    @Test
    fun hkdfRfc5869TestCase1() {
        val okm = Hkdf.derive(
            JvmCrypto,
            ikm = ByteArray(22) { 0x0b },
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42,
        )
        assertContentEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"), okm)
    }

    @Test
    fun chachaPolyRfc8439Section282() {
        val key = ByteArray(32) { (0x80 + it).toByte() }
        val nonce = hex("070000004041424344454647")
        val aad = hex("50515253c0c1c2c3c4c5c6c7")
        val plaintext = ("Ladies and Gentlemen of the class of '99: If I could offer you only one tip " +
            "for the future, sunscreen would be it.").encodeToByteArray()
        val sealed = JvmCrypto.chachaSeal(key, nonce, plaintext, aad)
        assertContentEquals(hex("d31a8d34648e60db7b86afbc53ef7ec2"), sealed.copyOfRange(0, 16))
        assertContentEquals(hex("1ae10b594f09e26a7e902ecbd0600691"), sealed.copyOfRange(sealed.size - 16, sealed.size))
        assertContentEquals(plaintext, JvmCrypto.chachaOpen(key, nonce, sealed, aad))
        sealed[0] = (sealed[0].toInt() xor 1).toByte()
        assertNull(JvmCrypto.chachaOpen(key, nonce, sealed, aad))
    }
}
