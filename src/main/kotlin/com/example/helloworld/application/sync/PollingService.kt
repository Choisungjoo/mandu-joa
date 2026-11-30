package com.example.helloworld.application.sync

import com.example.helloworld.config.PollingProperties
import com.example.helloworld.persistence.sync.SyncStore
import com.example.helloworld.provider.Credentials
import com.example.helloworld.provider.CredentialStore
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service

/**
 * Runs every due configuration once (ADR 0005, section 2). Each one is isolated: a failure is
 * recorded by the engine and the loop moves on, so one broken integration does not stop others.
 */
@Service
class PollingService(
    private val store: SyncStore,
    private val engine: SyncEngine,
    private val props: PollingProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Returns the results of this tick, in run order. */
    fun runDue(): List<SyncResult> = store.dueConfigurationIds(props.batchSize).map { id ->
        try {
            engine.sync(id, SyncTrigger.SCHEDULED)
        } catch (e: Exception) {
            // The engine records failures itself; this only guards against bugs in that path.
            log.error("Polling configuration {} could not be run", id, e)
            SyncResult(SyncResult.Status.FAILED, error = e.message)
        }
    }
}

/**
 * Until a secret store exists (Google ticket), only accounts without credentials can be synced.
 * `credential_ref` is a reference, never a secret (CLAUDE.md), so an unresolvable reference fails
 * the run with a recorded error instead of guessing.
 */
@Component
class ReferenceOnlyCredentialStore : CredentialStore {
    override fun resolve(credentialRef: String?): Credentials =
        if (credentialRef == null) Credentials.NONE
        else throw IllegalStateException("No secret store is configured to resolve credential reference $credentialRef")
}
