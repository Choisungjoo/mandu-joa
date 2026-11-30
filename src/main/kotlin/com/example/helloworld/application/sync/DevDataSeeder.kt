package com.example.helloworld.application.sync

import com.example.helloworld.config.PollingProperties
import com.example.helloworld.persistence.audit.AuditEvent
import com.example.helloworld.persistence.audit.AuditEventRepository
import com.example.helloworld.persistence.integration.ConnectedAccount
import com.example.helloworld.persistence.integration.ConnectedAccountRepository
import com.example.helloworld.persistence.organization.Organization
import com.example.helloworld.persistence.organization.OrganizationRepository
import com.example.helloworld.persistence.sync.PollingConfiguration
import com.example.helloworld.persistence.sync.PollingConfigurationRepository
import com.example.helloworld.provider.mock.MockProvider
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Creates demo data in `dev` (`app.mock.seed=true`), so a fresh `docker compose up` starts
 * syncing (ADR 0005, section 4): a demo organization, a mock connected account and its
 * `LOCATIONS` polling configuration. Runs only once: it does nothing when the demo
 * organization already exists.
 */
@Component
@ConditionalOnProperty(prefix = "app.mock", name = ["seed"], havingValue = "true")
class DevDataSeeder(
    private val registry: ProviderRegistry,
    private val organizations: OrganizationRepository,
    private val accounts: ConnectedAccountRepository,
    private val configurations: PollingConfigurationRepository,
    private val auditEvents: AuditEventRepository,
    private val polling: PollingProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @EventListener(ApplicationReadyEvent::class)
    @Transactional
    fun seed() {
        if (registry.find(MockProvider.CODE) == null) {
            log.warn("app.mock.seed is on but the mock provider is not active (app.provider.mode is not mock); nothing seeded")
            return
        }
        if (organizations.findBySlug(DEMO_SLUG).isPresent) return

        val organization = organizations.save(Organization("Demo organization", DEMO_SLUG))
        val account = accounts.save(
            ConnectedAccount(organization, MockProvider.CODE, DEMO_ACCOUNT).apply { displayName = "Mock account" },
        )
        configurations.save(
            PollingConfiguration.forAccount(account).apply { intervalSeconds = polling.defaultInterval.seconds.toInt() },
        )
        auditEvents.save(
            AuditEvent.bySystem(organization.id, "demo.seeded", "connected_account", account.id, """{"provider":"MOCK"}"""),
        )
        log.info("Seeded demo organization '{}' with mock account '{}'", DEMO_SLUG, DEMO_ACCOUNT)
    }

    companion object {
        const val DEMO_SLUG = "demo"
        const val DEMO_ACCOUNT = "mock-account-1"
    }
}
