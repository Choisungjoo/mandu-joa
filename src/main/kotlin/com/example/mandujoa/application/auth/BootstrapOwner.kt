package com.example.mandujoa.application.auth

import com.example.mandujoa.persistence.audit.AuditEvent
import com.example.mandujoa.persistence.audit.AuditEventRepository
import com.example.mandujoa.persistence.auth.AuthStore
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * The first organization and its owner (ADR 0009 §3), from the environment only:
 * `BOOTSTRAP_ORGANIZATION_NAME`, `BOOTSTRAP_OWNER_EMAIL` and `BOOTSTRAP_OWNER_PASSWORD`.
 *
 * Runs once, when no user exists; afterwards the variables are ignored. With exactly one
 * organization already there (the dev demo data) it becomes the owner's; otherwise a new one is
 * created. Runs after the dev data seeder, so dev ends with one organization. Never logs the password.
 */
@Component
class BootstrapOwner(
    private val store: AuthStore,
    private val encoder: PasswordEncoder,
    private val auditEvents: AuditEventRepository,
    private val json: ObjectMapper,
    private val env: Environment,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    enum class Result { CREATED, USERS_EXIST, NOT_CONFIGURED }

    @EventListener(ApplicationReadyEvent::class)
    @Order(ORDER)
    @Transactional
    fun run(): Result {
        if (store.userCount() > 0) return Result.USERS_EXIST
        val email = env.getProperty(EMAIL)?.trim().orEmpty()
        val password = env.getProperty(PASSWORD).orEmpty()
        val name = env.getProperty(ORGANIZATION)?.trim().orEmpty()
        if (email.isEmpty() && password.isEmpty()) {
            log.warn("No user exists and {} / {} are not set: nobody can sign in until they are", EMAIL, PASSWORD)
            return Result.NOT_CONFIGURED
        }
        // A half-set or weak bootstrap is a mistake by the installer: refuse to start rather than run without an owner.
        check(EMAIL_SHAPE.matches(email)) { "$EMAIL must be an email address" }
        AuthService.passwordProblem(password)?.let { throw IllegalStateException("$PASSWORD is not usable: $it") }

        val existing = store.organizationIds(2)
        val organizationId = if (existing.size == 1) existing.single() else {
            check(name.isNotEmpty()) { "$ORGANIZATION is required: there is no single organization to reuse" }
            UUID.randomUUID().also { store.insertOrganization(it, name.take(200), freeSlug(name)) }
        }
        val userId = UUID.randomUUID()
        store.insertUser(userId, email, null, encoder.encode(password))
        store.insertMembership(organizationId, userId, Actor.Role.OWNER.name)
        auditEvents.save(AuditEvent.bySystem(organizationId, "auth.bootstrap_owner_created", "app_user", userId,
            json.writeValueAsString(mapOf("email" to email, "organizationReused" to (existing.size == 1)))))
        log.info("Created the first owner {} (organization {})", email, organizationId)
        return Result.CREATED
    }

    private fun freeSlug(name: String): String {
        val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(80).ifEmpty { "organization" }
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { !store.slugTaken(it) }
    }

    companion object {
        const val ORGANIZATION = "BOOTSTRAP_ORGANIZATION_NAME"
        const val EMAIL = "BOOTSTRAP_OWNER_EMAIL"
        const val PASSWORD = "BOOTSTRAP_OWNER_PASSWORD"
        /** After [com.example.mandujoa.application.sync.DevDataSeeder]. */
        const val ORDER = 100
        private val EMAIL_SHAPE = Regex("^[^@\\s]+@[^@\\s]+$")
    }
}
