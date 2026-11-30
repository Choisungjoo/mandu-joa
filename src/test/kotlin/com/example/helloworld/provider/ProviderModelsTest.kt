package com.example.helloworld.provider

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.UUID

class ProviderModelsTest {

    @Test
    fun `records without a stable external ID are rejected before they reach the database`() {
        assertThatThrownBy { ProviderReview(externalReviewId = " ") }.hasMessageContaining("externalReviewId")
        assertThatThrownBy { ProviderLocation(externalLocationId = "") }.hasMessageContaining("externalLocationId")
        assertThatThrownBy { ProviderInteraction(externalInteractionId = "", type = ProviderInteractionType.QUESTION) }
            .hasMessageContaining("externalInteractionId")
        assertThatThrownBy {
            ProviderInteraction(externalInteractionId = "i-1", type = ProviderInteractionType.OWNER_REPLY, externalReviewId = "")
        }.hasMessageContaining("externalReviewId")
    }

    @Test
    fun `star ratings outside 1 to 5 are rejected`() {
        assertThatThrownBy { ProviderReview(externalReviewId = "r-1", starRating = 6) }.hasMessageContaining("starRating")
        assertThat(ProviderReview(externalReviewId = "r-1", starRating = null).starRating).isNull()
    }

    @Test
    fun `a page without a next token is the last page`() {
        assertThat(Page(listOf(1, 2), null).isLast).isTrue()
        assertThat(Page(listOf(1), "t2").isLast).isFalse()
        assertThatThrownBy { Page(emptyList<Int>(), "") }.hasMessageContaining("nextPageToken")
    }

    @Test
    fun `credentials never show their values`() {
        val account = AccountContext(UUID.randomUUID(), "MOCK", "acc-1", Credentials(mapOf("token" to "s3cret")))
        assertThat(account.toString()).doesNotContain("s3cret").contains("token")
    }

    @Test
    fun `error categories say whether a fast retry makes sense`() {
        assertThat(ProviderException.Category.entries.filter { it.retryable })
            .containsExactlyInAnyOrder(ProviderException.Category.RATE_LIMITED, ProviderException.Category.TRANSIENT)
        assertThat(ProviderException(ProviderException.Category.AUTH_EXPIRED, "expired").errorCode).isEqualTo("AUTH_EXPIRED")
    }
}
