package com.example.mandujoa.provider

/**
 * Resolves `connected_accounts.credential_ref` into secrets. Only the reference is stored in the
 * database; tokens live encrypted in `oauth_credentials` (`EncryptedCredentialStore`, ADR 0006). The
 * mock provider needs none.
 */
fun interface CredentialStore {
    /** Returns [Credentials.NONE] when [credentialRef] is null. */
    fun resolve(credentialRef: String?): Credentials
}
