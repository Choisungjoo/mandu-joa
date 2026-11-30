package com.example.helloworld.provider

/**
 * Resolves `connected_accounts.credential_ref` into secrets. Only the reference is stored in the
 * database; tokens live in a secret store (CLAUDE.md). Ticket 3 defines the interface only: the
 * mock provider needs no credentials, and a real secret store comes with the Google ticket.
 */
fun interface CredentialStore {
    /** Returns [Credentials.NONE] when [credentialRef] is null. */
    fun resolve(credentialRef: String?): Credentials
}
