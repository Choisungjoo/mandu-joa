package com.example.mandujoa.provider.mock

import com.example.mandujoa.provider.ConnectionStatus
import com.example.mandujoa.provider.Page
import com.example.mandujoa.provider.ProviderException
import com.example.mandujoa.provider.ProviderException.Category
import com.example.mandujoa.provider.ProviderReview
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.InstanceOfAssertFactories
import org.junit.jupiter.api.Test
import java.time.Duration
import com.example.mandujoa.provider.ReviewSummary
import java.time.Instant

class MockRemoteTest {

    private val account = "acc-1"
    private val remote = MockRemote(pageSize = 3, locationsPerAccount = 2, initialReviewsPerLocation = 5)
    private val location get() = remote.locationIds(account).first()

    /** Follows page tokens to the end, like the engine will. */
    private fun allReviews(updatedSince: Instant? = null): List<ProviderReview> {
        val result = mutableListOf<ProviderReview>()
        var token: String? = null
        do {
            val page: Page<ProviderReview> = remote.listReviews(account, location, token, updatedSince)
            result += page.items
            token = page.nextPageToken
        } while (token != null)
        return result
    }

    @Test
    fun `the same account always gets the same seeded data`() {
        val other = MockRemote(pageSize = 3, locationsPerAccount = 2, initialReviewsPerLocation = 5)
        assertThat(remote.locationIds(account)).containsExactly("acc-1-loc-1", "acc-1-loc-2")
        assertThat(allReviews().map { it.externalReviewId to it.starRating })
            .isEqualTo(
                other.locationIds(account).first().let { loc ->
                    generateSequence(other.listReviews(account, loc, null, null)) { p ->
                        p.nextPageToken?.let { other.listReviews(account, loc, it, null) }
                    }.flatMap { it.items }.map { it.externalReviewId to it.starRating }.toList()
                },
            )
    }

    @Test
    fun `reviews are paged and every page token leads to the next slice`() {
        val first = remote.listReviews(account, location, null, null)
        assertThat(first.items).hasSize(3)
        assertThat(first.nextPageToken).isNotNull()
        val second = remote.listReviews(account, location, first.nextPageToken, null)
        assertThat(second.items).hasSize(2)
        assertThat(second.isLast).isTrue()
        assertThat(allReviews().map { it.externalReviewId }).doesNotHaveDuplicates().hasSize(5)
    }

    @Test
    fun `the mock reports its own average and count for the whole location on every page`() {
        val all = allReviews()
        val expected = ReviewSummary.of(all.mapNotNull { it.starRating }.average(), all.size)

        val first = remote.listReviews(account, location, null, null)
        assertThat(first.reviewSummary).isEqualTo(expected)
        assertThat(remote.listReviews(account, location, first.nextPageToken, null).reviewSummary).isEqualTo(expected)
        // An incremental listing returns fewer reviews but the same figures.
        assertThat(remote.listReviews(account, location, null, Instant.now()).reviewSummary).isEqualTo(expected)
    }

    @Test
    fun `generated and updated reviews are returned by an incremental listing`() {
        val before = allReviews()
        val since = before.maxOf { it.updatedAt!! }.plusNanos(1000)

        val added = remote.generateReviews(account, location, 2)
        val edited = remote.updateReviews(account, location, 1)

        val changed = allReviews(updatedSince = since)
        assertThat(changed.map { it.externalReviewId }).containsExactlyInAnyOrderElementsOf(added + edited)
        val editedReview = changed.single { it.externalReviewId == edited.single() }
        assertThat(editedReview.comment).endsWith("(edited 1)")
        assertThat(editedReview.starRating).isNotEqualTo(before.single { it.externalReviewId == edited.single() }.starRating)
        assertThat(allReviews()).hasSize(7)
    }

    @Test
    fun `answered reviews come with an owner reply interaction`() {
        val answered = allReviews().filter { it.answered }.map { it.externalReviewId }
        val replies = remote.listInteractions(account, location, null, null).items
        assertThat(replies.map { it.externalReviewId }).containsExactlyInAnyOrderElementsOf(answered)
    }

    @Test
    fun `queued failures are thrown once, in order, with realistic details`() {
        remote.failNext(Category.RATE_LIMITED, retryAfter = Duration.ofSeconds(30))
        remote.failNext(Category.TRANSIENT)

        assertThatThrownBy { remote.listReviews(account, location, null, null) }
            .asInstanceOf(InstanceOfAssertFactories.type(ProviderException::class.java))
            .satisfies({
                assertThat(it.category).isEqualTo(Category.RATE_LIMITED)
                assertThat(it.httpStatus).isEqualTo(429)
                assertThat(it.retryAfter).isEqualTo(Duration.ofSeconds(30))
            })
        assertThatThrownBy { remote.listLocations(account, null) }
            .isInstanceOf(ProviderException::class.java).hasMessageContaining("temporary")
        assertThat(remote.listReviews(account, location, null, null).items).isNotEmpty()
    }

    @Test
    fun `an expired token fails calls and connection checks until it is restored`() {
        remote.failNext(Category.AUTH_EXPIRED)
        assertThatThrownBy { remote.listLocations(account, null) }
            .isInstanceOf(ProviderException::class.java).extracting("category").isEqualTo(Category.AUTH_EXPIRED)

        assertThat(remote.checkConnection(account).state).isEqualTo(ConnectionStatus.State.REAUTH_REQUIRED)
        assertThatThrownBy { remote.listReviews(account, location, null, null) }.isInstanceOf(ProviderException::class.java)

        remote.restoreAuth(account)
        assertThat(remote.checkConnection(account)).isEqualTo(ConnectionStatus.OK)
    }

    @Test
    fun `a removed location is reported as not found`() {
        remote.removeLocation(account, location)
        assertThatThrownBy { remote.listReviews(account, "acc-1-loc-1", null, null) }
            .isInstanceOf(ProviderException::class.java).extracting("category").isEqualTo(Category.NOT_FOUND)
    }

    @Test
    fun `publishing a reply is idempotent per key`() {
        val reviewId = allReviews().first { !it.answered }.externalReviewId
        val first = remote.publishReply(account, location, reviewId, "Thanks!", "key-1")
        val again = remote.publishReply(account, location, reviewId, "Thanks!", "key-1")

        assertThat(again).isEqualTo(first)
        assertThat(allReviews().single { it.externalReviewId == reviewId }.answered).isTrue()
        assertThat(remote.listInteractions(account, location, null, null).items.count { it.externalReviewId == reviewId }).isEqualTo(1)
    }

    @Test
    fun `deleting a reply removes it, twice is harmless, and the mock keeps replies out of reviews`() {
        val reviewId = allReviews().first().externalReviewId
        remote.publishReply(account, location, reviewId, "Thanks!", "key-del")

        remote.deleteReply(account, location, reviewId)
        remote.deleteReply(account, location, reviewId)

        assertThat(allReviews().single { it.externalReviewId == reviewId }.answered).isFalse()
        assertThat(remote.listInteractions(account, location, null, null).items.none { it.externalReviewId == reviewId }).isTrue()
        // Replies come through InteractionSource, never inside reviews (ADR 0006): no removed-reply marking.
        assertThat(allReviews().all { it.ownerReply == null }).isTrue()
        assertThat(MockProvider(pageSize = 3).repliesEmbedded).isFalse()
    }
}
