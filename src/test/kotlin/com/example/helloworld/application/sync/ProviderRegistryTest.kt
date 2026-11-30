package com.example.helloworld.application.sync

import com.example.helloworld.PostgresTestConfiguration
import com.example.helloworld.provider.AccountContext
import com.example.helloworld.provider.ConnectionStatus
import com.example.helloworld.provider.LocationContext
import com.example.helloworld.provider.LocationSource
import com.example.helloworld.provider.Page
import com.example.helloworld.provider.ProviderIntegration
import com.example.helloworld.provider.ProviderLocation
import com.example.helloworld.provider.ProviderReview
import com.example.helloworld.provider.ReviewSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant

@SpringBootTest
@Import(PostgresTestConfiguration::class)
class ProviderRegistryTest(@Autowired private val jdbc: JdbcTemplate) {

    private open class LocationsOnly(override val code: String) : ProviderIntegration, LocationSource {
        override val displayName = code
        override fun checkConnection(account: AccountContext) = ConnectionStatus.OK
        override fun listLocations(account: AccountContext, pageToken: String?) = Page(emptyList<ProviderLocation>(), null)
    }

    private class WithReviews(code: String) : LocationsOnly(code), ReviewSource {
        override fun listReviews(location: LocationContext, pageToken: String?, updatedSince: Instant?) =
            Page(emptyList<ProviderReview>(), null)
    }

    private class NoLocations(override val code: String) : ProviderIntegration {
        override val displayName = code
        override fun checkConnection(account: AccountContext) = ConnectionStatus.OK
    }

    @Test
    fun `providers are looked up by code and expose only the capabilities they implement`() {
        val registry = ProviderRegistry(listOf(WithReviews("GOOGLE_BUSINESS_PROFILE"), LocationsOnly("FACEBOOK_PAGES")), jdbc)

        assertThat(registry.codes).containsExactlyInAnyOrder("GOOGLE_BUSINESS_PROFILE", "FACEBOOK_PAGES")
        assertThat(registry.reviews("GOOGLE_BUSINESS_PROFILE")).isNotNull()
        assertThat(registry.reviews("FACEBOOK_PAGES")).isNull()
        assertThat(registry.interactions("GOOGLE_BUSINESS_PROFILE")).isNull()
        assertThat(registry.publisher("GOOGLE_BUSINESS_PROFILE")).isNull()
        assertThat(registry.find("NOPE")).isNull()
        assertThatThrownBy { registry.get("NOPE") }.hasMessageContaining("NOPE")
    }

    @Test
    fun `two providers with the same code fail startup`() {
        assertThatThrownBy { ProviderRegistry(listOf(LocationsOnly("X"), WithReviews("X")), jdbc) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("share a code").hasMessageContaining("X")
    }

    @Test
    fun `a provider without location discovery fails startup`() {
        assertThatThrownBy { ProviderRegistry(listOf(NoLocations("Y")), jdbc) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("LocationSource").hasMessageContaining("Y")
    }

    @Test
    fun `a provider whose code has no integration_providers row fails the startup check`() {
        // V2 seeds GOOGLE_BUSINESS_PROFILE and FACEBOOK_PAGES.
        ProviderRegistry(listOf(LocationsOnly("GOOGLE_BUSINESS_PROFILE")), jdbc).checkProvidersAreKnown()

        assertThatThrownBy { ProviderRegistry(listOf(LocationsOnly("UNKNOWN_PROVIDER")), jdbc).checkProvidersAreKnown() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("integration_providers").hasMessageContaining("UNKNOWN_PROVIDER")
    }
}
