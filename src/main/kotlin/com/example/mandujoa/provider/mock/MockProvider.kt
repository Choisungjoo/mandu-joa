package com.example.mandujoa.provider.mock

import com.example.mandujoa.provider.AccountContext
import com.example.mandujoa.provider.ConnectionStatus
import com.example.mandujoa.provider.InteractionSource
import com.example.mandujoa.provider.LocationContext
import com.example.mandujoa.provider.LocationSource
import com.example.mandujoa.provider.Page
import com.example.mandujoa.provider.ProviderIntegration
import com.example.mandujoa.provider.ProviderInteraction
import com.example.mandujoa.provider.ProviderLocation
import com.example.mandujoa.provider.ProviderReview
import com.example.mandujoa.provider.PublishResult
import com.example.mandujoa.provider.ReplyPublisher
import com.example.mandujoa.provider.ReviewSource
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * In-memory provider for dev and tests (ADR 0005, section 4). It exists only when
 * `app.provider.mode=mock`; prod refuses that setting at startup (ProfileSafetyCheck).
 * It needs no credentials.
 */
@Component
@ConditionalOnProperty(prefix = "app.provider", name = ["mode"], havingValue = "mock")
class MockProvider(
    @Value("\${app.mock.page-size:10}") pageSize: Int,
) : ProviderIntegration, LocationSource, ReviewSource, InteractionSource, ReplyPublisher {

    /** The fake remote API; tests and dev tools drive it directly. */
    val remote = MockRemote(pageSize = pageSize)

    override val code = CODE
    override val displayName = "Mock provider"

    override fun checkConnection(account: AccountContext): ConnectionStatus =
        remote.checkConnection(account.externalAccountId)

    override fun listLocations(account: AccountContext, pageToken: String?): Page<ProviderLocation> =
        remote.listLocations(account.externalAccountId, pageToken)

    override fun listReviews(location: LocationContext, pageToken: String?, updatedSince: Instant?): Page<ProviderReview> =
        remote.listReviews(location.account.externalAccountId, location.externalLocationId, pageToken, updatedSince)

    override fun listInteractions(location: LocationContext, pageToken: String?, updatedSince: Instant?): Page<ProviderInteraction> =
        remote.listInteractions(location.account.externalAccountId, location.externalLocationId, pageToken, updatedSince)

    override fun publishReply(location: LocationContext, externalReviewId: String, text: String, idempotencyKey: String): PublishResult =
        remote.publishReply(location.account.externalAccountId, location.externalLocationId, externalReviewId, text, idempotencyKey)

    override fun deleteReply(location: LocationContext, externalReviewId: String, idempotencyKey: String) =
        remote.deleteReply(location.account.externalAccountId, location.externalLocationId, externalReviewId)

    companion object {
        /** Matches the `integration_providers` row added by V6. */
        const val CODE = "MOCK"
    }
}
