package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CommunityNearbyMergeTest {
    private val center = GeoCoordinate(latitude = 47.60, longitude = 13.00)

    @Test
    fun publishedHikesTakeThePageFirstAndCuratedTrailsFillOnlyTheRoomLeft() {
        val published = listOf(published("near", 0.01), published("far", 0.05))
        val curated = listOf(curated(1, 0.02), curated(2, 0.03), curated(3, 0.04))

        val answer = CommunityNearbyMerge.merged(
            PublishedListingsAnswer.Listings(published),
            CuratedTrailOutcome.Trails(curated),
            limit = 3,
            center = center
        )

        // Two published hikes leave room for one curated trail; the page then reads nearest first.
        assertThat(answer.listings.map { it.id })
            .containsExactly("near", CommunityIdentity.curated(1), "far")
            .inOrder()
        assertThat(answer.notice).isNull()
        assertThat(answer.failureOutage).isNull()
    }

    @Test
    fun aFullPageOfPublishedHikesLeavesNoRoomAndNoCuratedNotice() {
        val published = (1..3).map { published("p$it", it * 0.01) }

        val answer = CommunityNearbyMerge.merged(
            PublishedListingsAnswer.Listings(published),
            CuratedTrailOutcome.Failed(CuratedTrailOutage.OFFLINE),
            limit = 3,
            center = center
        )

        assertThat(answer.listings.map { it.id }).containsExactly("p1", "p2", "p3").inOrder()
        assertThat(answer.notice).isNull()
    }

    @Test
    fun publishedRowsBeyondTheLimitAreDropped() {
        val published = (1..5).map { published("p$it", it * 0.01) }

        val answer = CommunityNearbyMerge.merged(
            PublishedListingsAnswer.Listings(published),
            CuratedTrailOutcome.Trails(listOf(curated(1, 0.001))),
            limit = 2,
            center = center
        )

        assertThat(answer.listings.map { it.id }).containsExactly("p1", "p2").inOrder()
    }

    @Test
    fun aPublishedOutageStillListsTheCuratedTrailsWithoutAWord() {
        val answer = CommunityNearbyMerge.merged(
            PublishedListingsAnswer.Failed(PublishedHikeOutage.REFUSED),
            CuratedTrailOutcome.Trails(listOf(curated(1, 0.01))),
            limit = 10,
            center = center
        )

        assertThat(answer.listings.map { it.id }).containsExactly(CommunityIdentity.curated(1))
        assertThat(answer.notice).isNull()
        assertThat(answer.failureOutage).isNull()
    }

    @Test
    fun aCuratedOutageBesidePublishedRowsIsNotedNotFailed() {
        val answer = CommunityNearbyMerge.merged(
            PublishedListingsAnswer.Listings(listOf(published("p", 0.01))),
            CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED),
            limit = 10,
            center = center
        )

        assertThat(answer.listings.map { it.id }).containsExactly("p")
        assertThat(answer.notice).isEqualTo(CuratedTrailNotice.RateLimited)
        assertThat(answer.failureOutage).isNull()
    }

    @Test
    fun aPartialCuratedAnswerIsNotedAsIncomplete() {
        val answer = CommunityNearbyMerge.merged(
            PublishedListingsAnswer.Listings(listOf(published("p", 0.01))),
            CuratedTrailOutcome.Trails(
                listOf(curated(1, 0.02)),
                isComplete = false,
                outage = CuratedTrailOutage.UNAVAILABLE
            ),
            limit = 10,
            center = center
        )

        assertThat(answer.listings).hasSize(2)
        assertThat(answer.notice).isEqualTo(CuratedTrailNotice.Incomplete(CuratedTrailOutage.UNAVAILABLE))
    }

    @Test
    fun nothingFromEitherFailsWithThePublishedHalfsOutageFirst() {
        val offline = CommunityNearbyMerge.merged(
            PublishedListingsAnswer.Failed(PublishedHikeOutage.OFFLINE),
            CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED),
            limit = 10,
            center = center
        )
        assertThat(offline.listings).isEmpty()
        assertThat(offline.failureOutage).isEqualTo(CuratedTrailOutage.OFFLINE)
        assertThat(offline.notice).isEqualTo(CuratedTrailNotice.Offline)

        for (outage in listOf(
            PublishedHikeOutage.THROTTLED,
            PublishedHikeOutage.REFUSED,
            PublishedHikeOutage.UNAVAILABLE
        )) {
            val failed = CommunityNearbyMerge.merged(
                PublishedListingsAnswer.Failed(outage),
                CuratedTrailOutcome.Trails(emptyList()),
                limit = 10,
                center = center
            )
            assertThat(failed.failureOutage).isEqualTo(CuratedTrailOutage.UNAVAILABLE)
        }
    }

    @Test
    fun nothingFromEitherWithoutAnOutageIsAnEmptyCommunity() {
        val answer = CommunityNearbyMerge.merged(
            PublishedListingsAnswer.Listings(emptyList()),
            CuratedTrailOutcome.Trails(emptyList()),
            limit = 10,
            center = center
        )

        assertThat(answer.listings).isEmpty()
        assertThat(answer.failureOutage).isNull()
        assertThat(answer.notice).isEqualTo(CuratedTrailNotice.NoTrails)
    }

    @Test
    fun aCuratedFailureWithNothingPublishedFailsWithItsOwnOutage() {
        val answer = CommunityNearbyMerge.merged(
            PublishedListingsAnswer.Listings(emptyList()),
            CuratedTrailOutcome.Failed(CuratedTrailOutage.RATE_LIMITED),
            limit = 10,
            center = center
        )

        assertThat(answer.failureOutage).isEqualTo(CuratedTrailOutage.RATE_LIMITED)
        assertThat(answer.notice).isEqualTo(CuratedTrailNotice.RateLimited)
    }

    private fun published(id: String, offsetDegrees: Double) = CommunityListing(
        id = id,
        origin = CommunityOrigin.COMMUNITY,
        title = id,
        distanceMeters = 1_000.0,
        trailhead = GeoCoordinate(center.latitude + offsetDegrees, center.longitude),
        publication = CommunityPublication(submissionId = "s-$id", authorId = "a-$id", authorName = "")
    )

    private fun curated(relationId: Long, offsetDegrees: Double): CuratedTrail {
        val start = GeoCoordinate(center.latitude + offsetDegrees, center.longitude)
        val end = GeoCoordinate(start.latitude + 0.001, start.longitude + 0.001)
        return CuratedTrail(
            relationId = relationId,
            title = "Trail $relationId",
            route = listOf(
                RouteCoordinate(start.latitude, start.longitude),
                RouteCoordinate(end.latitude, end.longitude)
            ),
            distanceMeters = 150.0,
            trailhead = start,
            bounds = requireNotNull(CuratedTrailBoundingBox.from(listOf(start, end)))
        )
    }
}
