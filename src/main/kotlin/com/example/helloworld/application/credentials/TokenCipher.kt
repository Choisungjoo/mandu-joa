package com.example.helloworld.application.credentials

import org.slf4j.LoggerFactory
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The token encryption key (ADR 0006, section 3). It comes only from `TOKEN_ENCRYPTION_KEY`
 * (base64 of exactly 32 bytes); it is never committed and never stored in the database.
 * Staging and prod refuse to start without a valid one (ProfileSafetyCheck). In dev a missing
 * key gives a temporary one with a warning: stored tokens then stop decrypting after a restart,
 * and fake-server accounts are reconnected.
 */
@Component
class TokenKey(environment: Environment) {

    private val log = LoggerFactory.getLogger(javaClass)

    internal val bytes: ByteArray = environment.getProperty(ENV)?.takeIf { it.isNotBlank() }?.let(::decode)
        ?: if (environment.acceptsProfiles(Profiles.of("dev"))) {
            log.warn("{} is not set: using a temporary key. Stored tokens will not decrypt after a restart.", ENV)
            ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }
        } else {
            throw IllegalStateException("$ENV is required outside the dev profile")
        }

    /** A fingerprint of the key, stored with each row so keys can be rotated; never the key itself. */
    val id: String = "k1:" + MessageDigest.getInstance("SHA-256").digest(bytes).take(8).joinToString("") { "%02x".format(it) }

    override fun toString() = "TokenKey($id)"

    companion object {
        const val ENV = "TOKEN_ENCRYPTION_KEY"
        const val KEY_BYTES = 32

        /** Decodes and checks a key; the message never contains the key. */
        fun decode(base64: String): ByteArray {
            val bytes = try {
                Base64.getDecoder().decode(base64.trim())
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("$ENV is not valid base64")
            }
            require(bytes.size == KEY_BYTES) { "$ENV must decode to exactly $KEY_BYTES bytes (AES-256), not ${bytes.size}" }
            return bytes
        }
    }
}

/**
 * AES-256-GCM for token payloads: a fresh random 12-byte nonce per write, and a 128-bit tag that
 * makes a modified row fail to decrypt instead of yielding a wrong token. The row ID is bound as
 * associated data, so ciphertext copied onto another row does not decrypt either.
 */
@Component
class TokenCipher(private val key: TokenKey) {

    private val random = SecureRandom()

    class Sealed(val ciphertext: ByteArray, val nonce: ByteArray, val keyId: String)

    /** Thrown when a payload cannot be decrypted: another key, or a modified row. */
    class DecryptionFailed(message: String) : RuntimeException(message)

    val keyId: String get() = key.id

    fun encrypt(plaintext: ByteArray, associatedData: ByteArray): Sealed {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = cipher(Cipher.ENCRYPT_MODE, nonce)
        cipher.updateAAD(associatedData)
        return Sealed(cipher.doFinal(plaintext), nonce, key.id)
    }

    fun decrypt(ciphertext: ByteArray, nonce: ByteArray, keyId: String, associatedData: ByteArray): ByteArray {
        if (keyId != key.id) throw DecryptionFailed("Encrypted with another key ($keyId); the current key is ${key.id}")
        return try {
            cipher(Cipher.DECRYPT_MODE, nonce).apply { updateAAD(associatedData) }.doFinal(ciphertext)
        } catch (e: javax.crypto.AEADBadTagException) {
            throw DecryptionFailed("The stored token failed its integrity check")
        }
    }

    private fun cipher(mode: Int, nonce: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key.bytes, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        }

    private companion object {
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}
