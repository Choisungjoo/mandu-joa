package com.example.helloworld.application.sync

import com.example.helloworld.provider.InteractionSource
import com.example.helloworld.provider.LocationSource
import com.example.helloworld.provider.ProviderIntegration
import com.example.helloworld.provider.ReplyPublisher
import com.example.helloworld.provider.ReviewSource
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/**
 * All provider beans, by `integration_providers.code` (ADR 0005, section 1).
 *
 * It lives in `application`, not `provider`, because one of its checks reads the database and
 * `provider` may not use `persistence` (ADR 0003). Startup fails when:
 * - two providers share a code, or a provider does not implement [LocationSource] (checked when the bean is built);
 * - a provider's code has no row in `integration_providers` (checked after Flyway, on [ApplicationReadyEvent]).
 */
@Component
class ProviderRegistry(providers: List<ProviderIntegration>, private val jdbc: JdbcTemplate) {

    private val byCode: Map<String, ProviderIntegration> = validated(providers)

    val codes: Set<String> get() = byCode.keys

    fun find(code: String): ProviderIntegration? = byCode[code]

    fun get(code: String): ProviderIntegration =
        find(code) ?: throw IllegalArgumentException("No provider is registered for code $code")

    fun locations(code: String): LocationSource = get(code) as LocationSource

    fun reviews(code: String): ReviewSource? = find(code) as? ReviewSource

    fun interactions(code: String): InteractionSource? = find(code) as? InteractionSource

    fun publisher(code: String): ReplyPublisher? = find(code) as? ReplyPublisher

    @EventListener(ApplicationReadyEvent::class)
    fun checkProvidersAreKnown() {
        if (byCode.isEmpty()) return
        val known = jdbc.queryForList("SELECT code FROM integration_providers", String::class.java).toSet()
        val unknown = byCode.keys - known
        check(unknown.isEmpty()) {
            "Providers have no row in integration_providers (add one with a Flyway migration): ${unknown.sorted()}"
        }
    }

    private companion object {
        fun validated(providers: List<ProviderIntegration>): Map<String, ProviderIntegration> {
            val duplicates = providers.groupBy { it.code }.filterValues { it.size > 1 }.keys
            check(duplicates.isEmpty()) { "Providers share a code: ${duplicates.sorted()}" }
            val withoutLocations = providers.filter { it !is LocationSource }.map { it.code }
            check(withoutLocations.isEmpty()) { "Providers must implement LocationSource: ${withoutLocations.sorted()}" }
            return providers.associateBy { it.code }
        }
    }
}
