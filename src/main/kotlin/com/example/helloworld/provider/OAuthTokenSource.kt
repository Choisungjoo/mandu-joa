package com.example.helloworld.provider

import java.time.Instant

/**
 * Optional capability: the provider's OAuth 2.0 token endpoint (ADR 0006, section 3). These are
 * HTTP calls, so they live with the provider; storing and encrypting tokens is the application's
 * job (`TokenService`). Implemented by the Google provider in step 2.
 */
interface OAuthTokenSource {
    /** Exchanges an authorization code (with its PKCE verifier) for tokens. */
    fun exchangeCode(code: String, codeVerifier: String, redirectUri: String): TokenSet

    /**
     * Gets a new access token. Throws [ProviderException] with `AUTH_EXPIRED` when the refresh
     * token is no longer valid (`invalid_grant`): the account must be reconnected.
     */
    fun refresh(refreshToken: String): TokenSet

    /** Revokes the grant at the provider. A token that is already invalid counts as revoked. */
    fun revoke(token: String)
}

/**
 * Optional capability: builds the provider's consent-screen URL for the authorization code flow
 * with PKCE (ADR 0006, section 4). [codeChallenge] is the S256 challenge of the stored verifier.
 */
interface OAuthConsent {
    fun authorizationUrl(state: String, codeChallenge: String, redirectUri: String): String
}

/**
 * Tokens as the provider returned them. [refreshToken] is null when the provider did not send a
 * new one (a refresh usually keeps the old one). [toString] never shows a token.
 */
class TokenSet(
    val accessToken: String,
    val refreshToken: String?,
    val expiresAt: Instant?,
    val scopes: String? = null,
) {
    init {
        require(accessToken.isNotBlank()) { "accessToken must not be blank" }
    }

    override fun toString() = "TokenSet(expiresAt=$expiresAt, scopes=$scopes, refreshToken=${if (refreshToken == null) "none" else "present"})"
}
