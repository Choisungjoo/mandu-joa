package com.example.helloworld.application.credentials

import com.example.helloworld.provider.AccountContext
import com.example.helloworld.provider.CredentialStore
import com.example.helloworld.provider.Credentials
import com.example.helloworld.provider.OAuthTokenSource
import com.example.helloworld.provider.ProviderException
import com.example.helloworld.provider.ProviderIntegration
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Builds the [AccountContext] for a provider call and handles OAuth expiry the same way for the
 * polling engine, the connection check and (later) publishing (ADR 0006, section 3):
 *
 * - before a call, an OAuth token that expires within 5 minutes is refreshed under the row lock;
 * - when a call still fails with `AUTH_EXPIRED`, the token is refreshed once and the call retried
 *   once. A second `AUTH_EXPIRED`, or `invalid_grant` on refresh, is passed on: the caller marks
 *   the account `REAUTH_REQUIRED`.
 *
 * Providers without [OAuthTokenSource] (the mock), and references that are not `oauth:`, get the
 * plain [CredentialStore] result and no retry.
 */
@Component
class ProviderCredentials(
    private val credentials: CredentialStore,
    private val tokens: TokenService,
) {
    /** One account's credentials, with the provider that may refresh them. */
    inner class Session internal constructor(
        private val provider: ProviderIntegration,
        private val credentialRef: String?,
        private var account: AccountContext,
    ) {
        private var refreshed = false

        val current: AccountContext get() = account

        /** Runs [call]; on the first `AUTH_EXPIRED` refreshes the token and runs it once more. */
        fun <T> call(call: (AccountContext) -> T): T = try {
            call(account)
        } catch (e: ProviderException) {
            val source = provider as? OAuthTokenSource
            if (e.category != ProviderException.Category.AUTH_EXPIRED || refreshed || source == null || !isOAuth(credentialRef)) throw e
            refreshed = true
            val rejected = account.credentials[EncryptedCredentialStore.ACCESS_TOKEN] ?: throw e
            val fresh = tokens.refreshAfterRejection(credentialRef!!, rejected, source)
            account = account.copy(credentials = accessTokenCredentials(fresh))
            call(account)
        }
    }

    fun session(
        provider: ProviderIntegration, accountId: UUID, externalAccountId: String, credentialRef: String?,
    ): Session = Session(
        provider, credentialRef,
        AccountContext(accountId, provider.code, externalAccountId, resolve(provider, credentialRef)),
    )

    private fun resolve(provider: ProviderIntegration, credentialRef: String?): Credentials {
        val source = provider as? OAuthTokenSource
        return if (source != null && isOAuth(credentialRef)) accessTokenCredentials(tokens.accessToken(credentialRef!!, source))
        else credentials.resolve(credentialRef)
    }

    private fun isOAuth(ref: String?) = ref != null && CredentialRef.idOf(ref) != null

    private fun accessTokenCredentials(accessToken: String) =
        Credentials(mapOf(EncryptedCredentialStore.ACCESS_TOKEN to accessToken))
}
