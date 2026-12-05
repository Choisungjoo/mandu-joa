package com.example.helloworld.application.credentials

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment
import java.security.SecureRandom
import java.util.Base64

class TokenCipherTest {

    private fun randomKey(): String = Base64.getEncoder().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))

    private fun cipherWith(key: String, profile: String = "staging") =
        TokenCipher(TokenKey(MockEnvironment().apply { setActiveProfiles(profile); setProperty(TokenKey.ENV, key) }))

    private val aad = "oauth_credentials:row-1".toByteArray()

    @Test
    fun `a payload round-trips and every write uses a new nonce`() {
        val cipher = cipherWith(randomKey())
        val secret = "ya29.access-token".toByteArray()

        val a = cipher.encrypt(secret, aad)
        val b = cipher.encrypt(secret, aad)

        assertThat(cipher.decrypt(a.ciphertext, a.nonce, a.keyId, aad)).isEqualTo(secret)
        assertThat(a.nonce).hasSize(12).isNotEqualTo(b.nonce)
        assertThat(a.ciphertext).isNotEqualTo(b.ciphertext)
        assertThat(String(a.ciphertext, Charsets.ISO_8859_1)).doesNotContain("ya29")
    }

    @Test
    fun `a modified ciphertext fails to decrypt instead of giving a wrong token`() {
        val cipher = cipherWith(randomKey())
        val sealed = cipher.encrypt("token".toByteArray(), aad)
        sealed.ciphertext[0] = (sealed.ciphertext[0].toInt() xor 1).toByte()

        assertThatThrownBy { cipher.decrypt(sealed.ciphertext, sealed.nonce, sealed.keyId, aad) }
            .isInstanceOf(TokenCipher.DecryptionFailed::class.java).hasMessageContaining("integrity")
    }

    @Test
    fun `ciphertext copied onto another row does not decrypt`() {
        val cipher = cipherWith(randomKey())
        val sealed = cipher.encrypt("token".toByteArray(), aad)

        assertThatThrownBy { cipher.decrypt(sealed.ciphertext, sealed.nonce, sealed.keyId, "oauth_credentials:row-2".toByteArray()) }
            .isInstanceOf(TokenCipher.DecryptionFailed::class.java)
    }

    @Test
    fun `another key cannot read the row, and the key id says why`() {
        val sealed = cipherWith(randomKey()).encrypt("token".toByteArray(), aad)
        val other = cipherWith(randomKey())

        assertThat(sealed.keyId).startsWith("k1:").isNotEqualTo(other.keyId)
        assertThatThrownBy { other.decrypt(sealed.ciphertext, sealed.nonce, sealed.keyId, aad) }
            .isInstanceOf(TokenCipher.DecryptionFailed::class.java).hasMessageContaining("another key")
    }

    @Test
    fun `the key must be 32 bytes of base64, is required outside dev, and is never printed`() {
        val key = randomKey()
        assertThat(TokenKey(MockEnvironment().apply { setProperty(TokenKey.ENV, key) }).toString()).doesNotContain(key)

        assertThatThrownBy { cipherWith(Base64.getEncoder().encodeToString(ByteArray(16))) }.hasMessageContaining("32 bytes")
        assertThatThrownBy { cipherWith("not base64 !!") }.hasMessageContaining("base64")
        assertThatThrownBy { TokenKey(MockEnvironment().apply { setActiveProfiles("prod") }) }.hasMessageContaining("required")

        // dev without a key gets a temporary one
        val devKey = TokenKey(MockEnvironment().apply { setActiveProfiles("dev") })
        assertThat(devKey.id).startsWith("k1:")
    }
}
