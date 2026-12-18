package app.openhikes.feature.community

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.MergedCommunityNearbyRepository
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.CuratedTrail
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PublishedHikeOutage
import app.openhikes.core.model.TrailStopSearchResult
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakePublishedHikeSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.PublishedHikeFixtures
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeCommunityBlockListRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Community list with hikes other hikers published: beside the curated trails, left out in a
 * build that cannot read them, through every published outage, and without the hikers blocked here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityBrowsePublishedHikesTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun publishedHikesAreListedBesideTheCuratedTrailsAndDrawnOnTheMap() = runTest {
        val published = FakePublishedHikeSource()
        val harness = Harness(published = published)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onStartBrowsing()
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val listings = harness.viewModel.uiState.value.listings
        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
        assertThat(listings.map { it.id }).containsExactly(
            PublishedHikeFixtures.SUNRISE_ID,
            PublishedHikeFixtures.RIDGE_ID,
            CommunityTestFixtures.almbachklammTrail().listingId
        )
        assertThat(listings.count { it.isPublished }).isEqualTo(2)
        assertThat(published.listingRequests.single().limit).isEqualTo(harness.curated.requestedLimits.single())
        assertThat(harness.overlayState.overlay.value?.routes?.map { it.listingId }.orEmpty())
            .containsAtLeast(PublishedHikeFixtures.SUNRISE_ID, PublishedHikeFixtures.RIDGE_ID)
        collector.cancel()
    }

    @Test
    fun aBuildWithoutATokenListsTheCuratedTrailsAloneAndAsksNothingPublished() = runTest {
        val published = FakePublishedHikeSource(isConfigured = false)
        val harness = Harness(published = published)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onStartBrowsing()
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
        assertThat(harness.viewModel.uiState.value.listings.map { it.isCurated }).containsExactly(true)
        assertThat(harness.sessionStore.snapshot.value.notice).isNull()
        assertThat(published.listingRequests).isEmpty()
        collector.cancel()
    }

    @Test
    fun publishedOutageStillListsTheCuratedTrailsAndFailsOnlyWhenNothingArrived() = runTest {
        for (outage in PublishedHikeOutage.entries) {
            val harness = Harness(published = FakePublishedHikeSource().apply { listingsOutage = outage })
            val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

            harness.viewModel.onStartBrowsing()
            advanceUntilIdle()
            harness.sessionScope.advanceUntilIdle()
            assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
            assertThat(harness.viewModel.uiState.value.listings).hasSize(1)

            harness.curated.trailsOutcome = CuratedTrailOutcome.Trails(emptyList())
            harness.viewModel.onRetry()
            advanceUntilIdle()
            harness.sessionScope.advanceUntilIdle()
            val expected = if (outage == PublishedHikeOutage.OFFLINE) {
                CuratedTrailOutage.OFFLINE
            } else {
                CuratedTrailOutage.UNAVAILABLE
            }
            assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.FAILED)
            assertThat(harness.viewModel.uiState.value.failureOutage).isEqualTo(expected)
            collector.cancel()
        }
    }

    @Test
    fun anEmptyCommunityAnswersThatThereAreNoTrailsHere() = runTest {
        val harness = Harness(
            curatedTrails = emptyList(),
            published = FakePublishedHikeSource(listings = emptyList())
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onStartBrowsing()
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityBrowsePhase.LOADED)
        assertThat(harness.viewModel.uiState.value.listings).isEmpty()
        assertThat(harness.sessionStore.snapshot.value.notice).isEqualTo(CuratedTrailNotice.NoTrails)
        collector.cancel()
    }

    @Test
    fun blockedHikersAreLeftOutOfTheRequestAndDroppedFromTheListAtOnce() = runTest {
        val published = FakePublishedHikeSource()
        val blockList = FakeCommunityBlockListRepository()
        blockList.block(PublishedHikeFixtures.RIDGE_AUTHOR_ID, PublishedHikeFixtures.RIDGE_AUTHOR_NAME)
        val harness = Harness(curatedTrails = emptyList(), published = published, blockList = blockList)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onStartBrowsing()
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(published.listingRequests.single().hiddenAuthorIds)
            .containsExactly(PublishedHikeFixtures.RIDGE_AUTHOR_ID)
        assertThat(harness.viewModel.uiState.value.listings.map { it.id })
            .containsExactly(PublishedHikeFixtures.SUNRISE_ID)

        harness.sessionStore.dropAuthor(PublishedHikeFixtures.SUNRISE_AUTHOR_ID)
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.listings).isEmpty()
        collector.cancel()
    }

    /** The store works in [sessionScope] itself, so advancing it until idle settles its searches. */
    private inner class Harness(
        curatedTrails: List<CuratedTrail> = listOf(CommunityTestFixtures.almbachklammTrail()),
        published: FakePublishedHikeSource,
        blockList: FakeCommunityBlockListRepository = FakeCommunityBlockListRepository()
    ) {
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.674, 13.019), zoom = 12.5))
        }
        val curated = FakeCuratedTrailSource(trailsOutcome = CuratedTrailOutcome.Trails(curatedTrails))
        val overlayState = CommunityOverlayState()
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = CommunitySessionStore(
            context = context,
            curatedTrailSource = curated,
            nearbyRepository = MergedCommunityNearbyRepository(curated, published, blockList),
            commonsPhotoSource = FakeCommonsPhotoSource(),
            stopPlaceSearchSource = NoStopPlaces,
            stagingManager = CommunityStagingManager(context, TestClock(), mainDispatcherRule.testDispatcher),
            mapCameraTracker = cameraTracker,
            communityOverlayState = overlayState,
            applicationScope = sessionScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        val viewModel = CommunityBrowseViewModel(
            sessionStore = sessionStore,
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailWalkController = FakeTrailWalkController(),
            mapCameraTracker = cameraTracker,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
    }

    private object NoStopPlaces : StopPlaceSearchSource {
        override suspend fun search(query: String, biasBounds: GeoBoundingBox?): Result<List<TrailStopSearchResult>> =
            Result.success(emptyList())

        override suspend fun reverseName(coordinate: GeoCoordinate): String? = "Berchtesgaden"

        override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = "Berchtesgaden"
    }
}
