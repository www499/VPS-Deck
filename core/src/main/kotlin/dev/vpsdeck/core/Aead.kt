package dev.vpsdeck.core

import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AEAD from the platform provider. The provider generates a fresh IV on every encryption. */
object Aead {
    private const val TRANSFORM = "AES/GCM/NoPadding"

    fun seal(key: SecretKey, bytes: ByteArray, domain: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(domain.toByteArray())
        require(cipher.iv.size == 12)
        return cipher.iv + cipher.doFinal(bytes)
    }

    fun open(key: SecretKey, bytes: ByteArray, domain: String): ByteArray {
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(domain.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }
}
