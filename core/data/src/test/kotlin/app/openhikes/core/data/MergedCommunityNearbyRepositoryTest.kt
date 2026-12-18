package app.openhikes.core.data

import app.openhikes.core.model.CommunitySearchArea
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PublishedHikeOutage
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakePublishedHikeSource
import app.openhikes.core.testing.PublishedHikeFixtures
import app.openhikes.core.testing.android.FakeCommunityBlockListRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class MergedCommunityNearbyRepositoryTest {
    private val area = CommunitySearchArea(center = GeoCoordinate(47.674, 13.019), radiusMeters = 15_000.0)
    private val curated = FakeCuratedTrailSource(
        trailsOutcome = CuratedTrailOutcome.Trails(
            listOf(CommunityTestFixtures.almbachklammTrail(), CommunityTestFixtures.gruensteinTrail())
        )
    )

    @Test
    fun asksBothHalvesWithOneLimitAndKeepsThePublishedHikesWithinIt() = runTest {
        val published = FakePublishedHikeSource()
        val repository = MergedCommunityNearbyRepository(curated, published, FakeCommunityBlockListRepository())

        val answer = repository.nearby(area, limit = 3)

        assertThat(published.listingRequests.single().limit).isEqualTo(3)
        assertThat(curated.requestedLimits).containsExactly(3)
        assertThat(answer.listings).hasSize(3)
        assertThat(answer.listings.count { it.isPublished }).isEqualTo(2)
        assertThat(answer.listings.map { it.id }).doesNotContain(CommunityTestFixtures.gruensteinTrail().listingId)
    }

    @Test
    fun leavesBlockedHikersOutOfTheRequest() = runTest {
        val published = FakePublishedHikeSource()
        val blockList = FakeCommunityBlockListRepository().apply {
            block(PublishedHikeFixtures.SUNRISE_AUTHOR_ID, PublishedHikeFixtures.SUNRISE_AUTHOR_NAME)
        }

        val answer = MergedCommunityNearbyRepository(curated, published, blockList).nearby(area, limit = 10)

        assertThat(published.listingRequests.single().hiddenAuthorIds)
            .containsExactly(PublishedHikeFixtures.SUNRISE_AUTHOR_ID)
        assertThat(answer.listings.map { it.id }).doesNotContain(PublishedHikeFixtures.SUNRISE_ID)
    }

    @Test
    fun aBuildThatCannotReadPublishedHikesNeverAsksAndListsTheCuratedTrailsAlone() = runTest {
        val published = FakePublishedHikeSource(isConfigured = false)

        val answer = MergedCommunityNearbyRepository(curated, published, FakeCommunityBlockListRepository())
            .nearby(area, limit = 10)

        assertThat(published.listingRequests).isEmpty()
        assertThat(answer.listings.all { it.isCurated }).isTrue()
        assertThat(answer.listings).hasSize(2)
        assertThat(answer.notice).isNull()
        assertThat(answer.failureOutage).isNull()
    }

    @Test
    fun aPublishedOutageLeavesTheCuratedTrailsListed() = runTest {
        val published = FakePublishedHikeSource().apply { listingsOutage = PublishedHikeOutage.THROTTLED }

        val answer = MergedCommunityNearbyRepository(curated, published, FakeCommunityBlockListRepository())
            .nearby(area, limit = 10)

        assertThat(answer.listings).hasSize(2)
        assertThat(answer.failureOutage).isNull()
    }
}
