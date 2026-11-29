package dev.offlineengine.core

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * [CryptoProvider] on javax.crypto: JDK 11+ ("ChaCha20-Poly1305") and Android API 28+
 * ("ChaCha20/Poly1305/NoPadding").
 */
public object JvmCrypto : CryptoProvider {
    private val chachaName: String by lazy {
        listOf("ChaCha20-Poly1305", "ChaCha20/Poly1305/NoPadding").first { name ->
            runCatching { Cipher.getInstance(name) }.isSuccess
        }
    }

    override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    override fun chachaSeal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray =
        cipher(Cipher.ENCRYPT_MODE, key, nonce).run {
            updateAAD(aad)
            doFinal(plaintext)
        }

    override fun chachaOpen(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray? =
        try {
            cipher(Cipher.DECRYPT_MODE, key, nonce).run {
                updateAAD(aad)
                doFinal(sealed)
            }
        } catch (e: AEADBadTagException) {
            null
        } catch (e: GeneralSecurityException) {
            null
        }

    private val random = SecureRandom()

    override fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray): Cipher =
        Cipher.getInstance(chachaName).apply {
            init(mode, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
        }
}
