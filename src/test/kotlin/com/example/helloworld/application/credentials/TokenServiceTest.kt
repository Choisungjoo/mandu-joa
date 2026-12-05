package com.example.helloworld.application.credentials

import com.example.helloworld.PostgresTestConfiguration
import com.example.helloworld.provider.OAuthTokenSource
import com.example.helloworld.provider.ProviderException
import com.example.helloworld.provider.TokenSet
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** ADR 0006, section 3: encrypted token storage and serialised refresh, on a real PostgreSQL. */
@SpringBootTest(properties = ["app.polling.enabled=false"])
@Import(PostgresTestConfiguration::class)
class TokenServiceTest(
    @Autowired private val tokens: TokenService,
    @Autowired private val store: EncryptedCredentialStore,
    @Autowired private val jdbc: JdbcTemplate,
) {
    /** A fake token endpoint that counts its calls and can be slow, to force overlapping refreshes. */
    private class FakeTokenSource(private val delayMillis: Long = 0, private val fail: Boolean = false) : OAuthTokenSource {
        val refreshes = AtomicInteger()
        override fun exchangeCode(code: String, codeVerifier: String, redirectUri: String) = error("not used")
        override fun refresh(refreshToken: String): TokenSet {
            if (fail) throw ProviderException(ProviderException.Category.AUTH_EXPIRED, "invalid_grant")
            val n = refreshes.incrementAndGet()
            Thread.sleep(delayMillis)
            return TokenSet("access-$n", null, Instant.now().plus(Duration.ofHours(1)))
        }
        override fun revoke(token: String) = Unit
    }

    private fun stored(expiresIn: Duration, refresh: String? = "refresh-secret") =
        tokens.store("GOOGLE_BUSINESS_PROFILE", TokenSet("access-0", refresh, Instant.now().plus(expiresIn), "business.manage"))

    @Test
    fun `tokens are stored encrypted and resolve to the access token only`() {
        val ref = stored(Duration.ofHours(1))
        assertThat(ref).startsWith("oauth:")

        val row = jdbc.queryForMap("SELECT ciphertext, nonce, key_id, granted_scopes FROM oauth_credentials WHERE id = ?::uuid", ref.removePrefix("oauth:"))
        val ciphertext = String(row["ciphertext"] as ByteArray, Charsets.ISO_8859_1)
        assertThat(ciphertext).doesNotContain("access-0").doesNotContain("refresh-secret")
        assertThat(row["nonce"] as ByteArray).hasSize(12)
        assertThat(row["key_id"] as String).startsWith("k1:")
        assertThat(row["granted_scopes"]).isEqualTo("business.manage")

        val credentials = store.resolve(ref)
        assertThat(credentials[EncryptedCredentialStore.ACCESS_TOKEN]).isEqualTo("access-0")
        assertThat(credentials["refresh_token"]).isNull()
        assertThat(credentials.toString()).doesNotContain("access-0")
    }

    @Test
    fun `a token is refreshed only when it is about to expire, keeping the refresh token`() {
        val source = FakeTokenSource()
        val fresh = stored(Duration.ofHours(1))
        assertThat(tokens.accessToken(fresh, source)).isEqualTo("access-0")
        assertThat(source.refreshes.get()).isZero()

        val expiring = stored(Duration.ofMinutes(2))
        assertThat(tokens.accessToken(expiring, source)).isEqualTo("access-1")
        assertThat(source.refreshes.get()).isEqualTo(1)
        // The provider sent no new refresh token, so the old one is kept and still works.
        assertThat(tokens.read(expiring).refreshToken).isEqualTo("refresh-secret")
        assertThat(tokens.read(expiring).expiresAt).isAfter(Instant.now().plus(Duration.ofMinutes(50)))
    }

    @Test
    fun `concurrent refreshes of one grant call the provider once`() {
        val source = FakeTokenSource(delayMillis = 300)
        val ref = stored(Duration.ofMinutes(1))
        val pool = Executors.newFixedThreadPool(4)
        try {
            val start = CountDownLatch(1)
            val results = (1..4).map { pool.submit<String> { start.await(); tokens.accessToken(ref, source) } }
            start.countDown()
            val accessTokens = results.map { it.get(20, TimeUnit.SECONDS) }

            assertThat(source.refreshes.get()).isEqualTo(1)
            assertThat(accessTokens).containsOnly("access-1")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `after a rejection the token is refreshed once, unless another run already replaced it`() {
        val source = FakeTokenSource()
        val ref = stored(Duration.ofHours(1))

        assertThat(tokens.refreshAfterRejection(ref, "access-0", source)).isEqualTo("access-1")
        // A second run that was also rejected with the old token gets the new one without a new call.
        assertThat(tokens.refreshAfterRejection(ref, "access-0", source)).isEqualTo("access-1")
        assertThat(source.refreshes.get()).isEqualTo(1)
    }

    @Test
    fun `a revoked grant or a missing refresh token means reconnecting`() {
        val revoked = stored(Duration.ofMinutes(1))
        assertThatThrownBy { tokens.accessToken(revoked, FakeTokenSource(fail = true)) }
            .isInstanceOf(ProviderException::class.java).extracting("category").isEqualTo(ProviderException.Category.AUTH_EXPIRED)
        // The failed refresh rolled back: the stored token is unchanged.
        assertThat(tokens.read(revoked).accessToken).isEqualTo("access-0")

        val noRefresh = stored(Duration.ofMinutes(1), refresh = null)
        assertThatThrownBy { tokens.accessToken(noRefresh, FakeTokenSource()) }
            .isInstanceOf(ProviderException::class.java).hasMessageContaining("reconnect")
    }

    @Test
    fun `a row that no longer decrypts asks for reconnection instead of failing obscurely`() {
        val ref = stored(Duration.ofHours(1))
        jdbc.update("UPDATE oauth_credentials SET key_id = 'k1:rotated-away' WHERE id = ?::uuid", ref.removePrefix("oauth:"))

        assertThatThrownBy { store.resolve(ref) }
            .isInstanceOf(ProviderException::class.java).hasMessageContaining("reconnect")
            .extracting("category").isEqualTo(ProviderException.Category.AUTH_EXPIRED)
    }

    @Test
    fun `deleting a grant removes the row, and references without one resolve to nothing`() {
        val ref = stored(Duration.ofHours(1))
        assertThat(tokens.delete(ref)).isTrue()
        assertThatThrownBy { store.resolve(ref) }.isInstanceOf(ProviderException::class.java)

        assertThat(store.resolve(null).toString()).contains("keys=[]")
        assertThatThrownBy { store.resolve("vault:abc") }.hasMessageContaining("Unknown credential reference")
    }
}
