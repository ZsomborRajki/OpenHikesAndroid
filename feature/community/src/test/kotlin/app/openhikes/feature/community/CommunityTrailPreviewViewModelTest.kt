package app.openhikes.feature.community

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.MergedCommunityNearbyRepository
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommunityCloudConfig
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PublishedHikeContents
import app.openhikes.core.model.PublishedHikeOutage
import app.openhikes.core.model.TrailStopSearchResult
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakePublishedHikeSource
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.PublishedHikeFixtures
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeCommunityBlockListRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityTrailPreviewViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun loadsTrailEnrichesElevationPublishesCommonsPinsScrubsAndImports() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val loaded = harness.viewModel.uiState.value
        assertThat(loaded.phase).isEqualTo(CommunityPreviewPhase.LOADED)
        assertThat(loaded.hasElevationChart).isTrue()
        assertThat(loaded.hasFilledElevation).isTrue()
        assertThat(loaded.photos).hasSize(2)
        assertThat(harness.sessionStore.photosForOwner(harness.trail.listingId)).hasSize(2)
        assertThat(
            harness.photosOverlayState.claimFor(CommunityTrailPreviewRoute(harness.trail.listingId))?.overlay?.pins
        ).hasSize(2)

        harness.viewModel.onScrubDistance(500.0)
        assertThat(harness.viewModel.scrubDistanceMeters.value).isWithin(0.1).of(500.0)
        assertThat(harness.highlightState.highlight.value).isNotNull()

        harness.viewModel.onImport()
        advanceUntilIdle()

        val importedId = harness.viewModel.uiState.value.pendingOpenHikeId
        assertThat(importedId).isNotNull()
        assertThat(harness.hikeRepo.hikes.first().single().importedFromListingId).isEqualTo(harness.trail.listingId)
        assertThat(harness.viewModel.uiState.value.isSaved).isTrue()
        collector.cancel()
    }

    @Test
    fun partialSaveStaysOnThePreviewAndRetryOffersThisVisitsDownloads() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()
        harness.hikeRepo.nextCommunityPhotoFailureIndices = setOf(1)

        harness.viewModel.onImport()
        advanceUntilIdle()

        val partial = harness.viewModel.uiState.value
        assertThat(partial.isSaved).isTrue()
        assertThat(partial.pendingOpenHikeId).isNull()
        assertThat(partial.missingPhotoCount).isEqualTo(1)

        harness.viewModel.onRetryFailedPhotos()
        advanceUntilIdle()

        val retried = harness.viewModel.uiState.value
        assertThat(retried.missingPhotoCount).isEqualTo(0)
        assertThat(retried.isRetryingPhotos).isFalse()
        assertThat(harness.hikeRepo.communityPhotoRetryStagedIds.single())
            .containsExactlyElementsIn(partial.photos.map { it.id })
        assertThat(harness.hikeRepo.observeHike(partial.existingHikeId!!).first()!!.photos).hasSize(2)
        collector.cancel()
    }

    @Test
    fun reopeningASavedTrailStillOffersThePhotosAnEarlierVisitMissed() = runTest {
        val trail = CommunityTestFixtures.almbachklammTrail()
        val savedId = HikeId("saved-trail")
        val hikeRepo = FakeHikeRepository(
            listOf(
                Hike(
                    id = savedId,
                    title = trail.title,
                    distanceMeters = 3_000.0,
                    dateEpochMillis = 1_780_000_000_000L,
                    route = trail.route,
                    importedFromListingId = trail.listingId
                )
            )
        ).apply { seedOwedCommunityPhotos(savedId, CommunityTestFixtures.sampleCommonsPhotos()) }
        val harness = createHarness(hikeRepo)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.existingHikeId).isEqualTo(savedId)
        assertThat(harness.viewModel.uiState.value.missingPhotoCount).isEqualTo(2)

        harness.viewModel.onRetryFailedPhotos()
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.missingPhotoCount).isEqualTo(0)
        assertThat(hikeRepo.observeHike(savedId).first()!!.photos).hasSize(2)

        harness.viewModel.onImport()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.pendingOpenHikeId).isEqualTo(savedId)
        collector.cancel()
    }

    @Test
    fun publishedHikeOpensFromThePublicDatabaseWithItsOwnPhotosAndNoCommonsSearch() = runTest {
        val published = FakePublishedHikeSource()
        val harness = createHarness(publishedSource = published, openListingId = PublishedHikeFixtures.SUNRISE_ID)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val loaded = harness.viewModel.uiState.value
        assertThat(loaded.phase).isEqualTo(CommunityPreviewPhase.LOADED)
        assertThat(loaded.canReportAndBlock).isTrue()
        assertThat(loaded.listing?.notes).isEqualTo("Left at four to reach the ridge for sunrise.")
        assertThat(loaded.listing?.route).isEqualTo(PublishedHikeFixtures.sunriseRoute())
        assertThat(loaded.hasFilledElevation).isFalse()
        assertThat(loaded.photos.map { it.id })
            .containsExactlyElementsIn(PublishedHikeFixtures.sunrisePhotos().map { it.id }).inOrder()
        assertThat(published.hikeRequests).containsExactly(PublishedHikeFixtures.SUNRISE_ID)
        assertThat(published.contributionRequests).containsExactly(PublishedHikeFixtures.SUNRISE_ID)
        assertThat(harness.commonsSource.trailRequests).isEmpty()
        // The second photo came without a pin, so only the first stands on the map.
        assertThat(
            harness.photosOverlayState.claimFor(CommunityTrailPreviewRoute(PublishedHikeFixtures.SUNRISE_ID))
                ?.overlay?.pins
        ).hasSize(1)
        collector.cancel()
    }

    @Test
    fun publishedHikeSavesWithItsSharerNamedAndNoLicense() = runTest {
        val harness = createHarness(
            publishedSource = FakePublishedHikeSource(),
            openListingId = PublishedHikeFixtures.SUNRISE_ID
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        harness.viewModel.onImport()
        advanceUntilIdle()

        val summary = harness.hikeRepo.hikes.first().single()
        assertThat(summary.importedFromListingId).isEqualTo(PublishedHikeFixtures.SUNRISE_ID)
        val saved = requireNotNull(harness.hikeRepo.observeHike(summary.id).first())
        assertThat(saved.photos).hasSize(2)
        assertThat(saved.photos.map { it.importedAuthorName }.toSet())
            .containsExactly(PublishedHikeFixtures.SUNRISE_AUTHOR_NAME)
        assertThat(saved.photos.map { it.license }.toSet()).containsExactly(null)
        collector.cancel()
    }

    @Test
    fun publishedHikeTakenDownSinceTheListShowsItIsGoneWithNothingToRetry() = runTest {
        val published = FakePublishedHikeSource().apply { goneListingIds = setOf(PublishedHikeFixtures.SUNRISE_ID) }
        val harness = createHarness(publishedSource = published, openListingId = PublishedHikeFixtures.SUNRISE_ID)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val gone = harness.viewModel.uiState.value
        assertThat(gone.phase).isEqualTo(CommunityPreviewPhase.GONE)
        assertThat(gone.canReportAndBlock).isFalse()
        assertThat(published.contributionRequests).isEmpty()
        collector.cancel()
    }

    @Test
    fun publishedHikeThatCannotBeReachedFailsAndRetriesOnceTheDatabaseAnswers() = runTest {
        val published = FakePublishedHikeSource().apply { hikeOutage = PublishedHikeOutage.OFFLINE }
        val harness = createHarness(publishedSource = published, openListingId = PublishedHikeFixtures.SUNRISE_ID)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityPreviewPhase.FAILED)

        published.hikeOutage = null
        harness.viewModel.onRetry()
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityPreviewPhase.LOADED)
        assertThat(published.hikeRequests).hasSize(2)
        collector.cancel()
    }

    @Test
    fun refusedOrThrottledHikeShowsTheFailureAndNeverAsksCommons() = runTest {
        for (outage in listOf(PublishedHikeOutage.REFUSED, PublishedHikeOutage.THROTTLED)) {
            val published = FakePublishedHikeSource().apply { hikeOutage = outage }
            val harness = createHarness(publishedSource = published, openListingId = PublishedHikeFixtures.SUNRISE_ID)
            val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
            advanceUntilIdle()
            harness.sessionScope.advanceUntilIdle()

            assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityPreviewPhase.FAILED)
            assertThat(harness.commonsSource.trailRequests).isEmpty()
            collector.cancel()
        }
    }

    @Test
    fun photoThatDidNotDownloadStaysOutOfTheSavedHike() = runTest {
        val photos = PublishedHikeFixtures.sunrisePhotos()
        val published = FakePublishedHikeSource().apply {
            contentsById = PublishedHikeFixtures.contents() + (
                PublishedHikeFixtures.SUNRISE_ID to PublishedHikeContents(
                    route = PublishedHikeFixtures.sunriseRoute(),
                    // An empty path is the fake's photo that failed to download.
                    photos = listOf(photos[0], photos[1].copy(localFilePath = ""))
                )
                )
        }
        val harness = createHarness(publishedSource = published, openListingId = PublishedHikeFixtures.SUNRISE_ID)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.photos).hasSize(2)

        harness.viewModel.onImport()
        advanceUntilIdle()

        val summary = harness.hikeRepo.hikes.first().single()
        assertThat(harness.hikeRepo.observeHike(summary.id).first()!!.photos).hasSize(1)
        collector.cancel()
    }

    @Test
    fun curatedTrailListsPhotosOtherHikersAddedAheadOfCommons() = runTest {
        val trail = CommunityTestFixtures.almbachklammTrail()
        val published = FakePublishedHikeSource(
            listings = emptyList(),
            contributionsByListingId = mapOf(
                trail.listingId to listOf(PublishedHikeFixtures.contributedPhoto(trail.listingId))
            )
        )
        val harness = createHarness(publishedSource = published)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val photos = harness.viewModel.uiState.value.photos
        assertThat(photos).hasSize(3)
        assertThat(photos.first().sharedBy?.contributionId).isNotNull()
        assertThat(photos.drop(1).none { it.isShared }).isTrue()
        assertThat(harness.viewModel.uiState.value.canReportAndBlock).isFalse()
        collector.cancel()
    }

    @Test
    fun contributionsThatFailToLoadLeaveTheTrailWhole() = runTest {
        val published = FakePublishedHikeSource().apply { contributionsOutage = PublishedHikeOutage.UNAVAILABLE }
        val harness = createHarness(publishedSource = published)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val loaded = harness.viewModel.uiState.value
        assertThat(loaded.phase).isEqualTo(CommunityPreviewPhase.LOADED)
        assertThat(loaded.photos).hasSize(2)
        collector.cancel()
    }

    @Test
    fun buildWithoutATokenNeverAsksForAddedPhotos() = runTest {
        val published = FakePublishedHikeSource(isConfigured = false)
        val harness = createHarness(publishedSource = published)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityPreviewPhase.LOADED)
        assertThat(published.contributionRequests).isEmpty()
        assertThat(published.listingRequests).isEmpty()
        collector.cancel()
    }

    @Test
    fun reportNamesTheListingAndItsSubmissionForTheReviewer() = runTest {
        val harness = createHarness(
            publishedSource = FakePublishedHikeSource(),
            openListingId = PublishedHikeFixtures.SUNRISE_ID
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val report = requireNotNull(harness.viewModel.report())
        assertThat(report.recipient).isEqualTo(REPORT_ADDRESS)
        assertThat(report.subject).isEqualTo("OpenHikes report: ${PublishedHikeFixtures.SUNRISE_ID}")
        assertThat(report.body).contains("CommunityHikeSubmission: submission-sunrise")
        collector.cancel()
    }

    @Test
    fun curatedTrailHasNothingToReport() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(harness.viewModel.report()).isNull()
        collector.cancel()
    }

    @Test
    fun blockingTheAuthorTakesTheirHikesOffTheListAndClosesThePreview() = runTest {
        val blockList = FakeCommunityBlockListRepository()
        val harness = createHarness(
            publishedSource = FakePublishedHikeSource(),
            blockList = blockList,
            openListingId = PublishedHikeFixtures.SUNRISE_ID
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        harness.viewModel.onBlockAuthor()
        advanceUntilIdle()

        assertThat(blockList.current.map { it.authorId }).containsExactly(PublishedHikeFixtures.SUNRISE_AUTHOR_ID)
        assertThat(blockList.current.single().name).isEqualTo(PublishedHikeFixtures.SUNRISE_AUTHOR_NAME)
        assertThat(harness.viewModel.uiState.value.isClosing).isTrue()
        assertThat(harness.sessionStore.listingById(PublishedHikeFixtures.SUNRISE_ID)).isNull()
        assertThat(harness.sessionStore.listingById(PublishedHikeFixtures.RIDGE_ID)).isNotNull()
        collector.cancel()
    }

    @Test
    fun blockingAContributorTakesTheirPhotosOffTheTrail() = runTest {
        val trail = CommunityTestFixtures.almbachklammTrail()
        val blockList = FakeCommunityBlockListRepository()
        val published = FakePublishedHikeSource(
            listings = emptyList(),
            contributionsByListingId = mapOf(
                trail.listingId to listOf(PublishedHikeFixtures.contributedPhoto(trail.listingId))
            )
        )
        val harness = createHarness(publishedSource = published, blockList = blockList)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.photos).hasSize(3)

        blockList.block(PublishedHikeFixtures.CONTRIBUTOR_ID, PublishedHikeFixtures.CONTRIBUTOR_NAME)
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.photos.none { it.isShared }).isTrue()
        assertThat(harness.sessionStore.photosForOwner(trail.listingId).none { it.isShared }).isTrue()
        collector.cancel()
    }

    /** A published hike opens from the list, as in the app: browse first so the store holds it. */
    private fun openFromList(sessionStore: CommunitySessionStore, sessionScope: TestScope, listingId: String) {
        sessionStore.startBrowsing()
        // The store searches in the session's background scope, which advanceUntilIdle leaves alone.
        sessionScope.testScheduler.runCurrent()
        checkNotNull(sessionStore.listingById(listingId)) { "the list never offered $listingId" }
    }

    private object NoStopPlaces : StopPlaceSearchSource {
        override suspend fun search(query: String, biasBounds: GeoBoundingBox?): Result<List<TrailStopSearchResult>> =
            Result.success(emptyList())

        override suspend fun reverseName(coordinate: GeoCoordinate): String? = null

        override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = null
    }

    private fun createHarness(
        hikeRepo: FakeHikeRepository = FakeHikeRepository(),
        publishedSource: FakePublishedHikeSource = FakePublishedHikeSource(isConfigured = false),
        blockList: FakeCommunityBlockListRepository = FakeCommunityBlockListRepository(),
        openListingId: String? = null
    ): PreviewTestHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trail = CommunityTestFixtures.almbachklammTrail()
        val curatedSource = FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(listOf(trail)),
            byRelationId = mapOf(trail.relationId to trail)
        )
        val commonsSource = stagedCommonsSource()
        val highlightState = RouteHighlightState()
        val photosOverlayState = TrailPhotosOverlayState()
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = CommunitySessionStore(
            context = context,
            curatedTrailSource = curatedSource,
            nearbyRepository = MergedCommunityNearbyRepository(curatedSource, publishedSource, blockList),
            commonsPhotoSource = commonsSource,
            stopPlaceSearchSource = NoStopPlaces,
            stagingManager = CommunityStagingManager(context, TestClock(), mainDispatcherRule.testDispatcher),
            mapCameraTracker = MapCameraTracker().apply {
                update(MapCameraState(center = trail.trailhead, zoom = 12.5))
            },
            communityOverlayState = CommunityOverlayState(),
            applicationScope = sessionScope.backgroundScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        openListingId?.let { openFromList(sessionStore, sessionScope, it) }
        val viewModel = CommunityTrailPreviewViewModel(
            listingId = openListingId ?: trail.listingId,
            context = context,
            sessionStore = sessionStore,
            curatedTrailSource = curatedSource,
            publishedHikeSource = publishedSource,
            blockList = blockList,
            cloudConfig = CommunityCloudConfig(apiToken = "test-token", reportAddress = REPORT_ADDRESS),
            commonsPhotoSource = commonsSource,
            stagingManager = CommunityStagingManager(context, TestClock(), mainDispatcherRule.testDispatcher),
            hikeRepository = hikeRepo,
            userSettingsRepository = FakeUserSettingsRepository(),
            routeElevationSource = FakeRouteElevationSource(cannedHeights = listOf(560.0, 620.0, 710.0, 640.0, 565.0)),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = highlightState,
            trailPhotosOverlayState = photosOverlayState,
            applicationScope = sessionScope.backgroundScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            ioDispatcher = mainDispatcherRule.testDispatcher
        )
        return PreviewTestHarness(
            trail,
            hikeRepo,
            highlightState,
            photosOverlayState,
            sessionScope,
            sessionStore,
            viewModel,
            commonsSource
        )
    }

    /** Commons photos along the trail, each with a staged copy, as a finished search leaves them. */
    private fun stagedCommonsSource(): FakeCommonsPhotoSource {
        val stagedPhoto = java.io.File.createTempFile("commons-preview-test-", ".jpg").apply {
            writeBytes(CommunityTestFixtures.TINY_JPEG_BYTES)
            deleteOnExit()
        }
        return FakeCommonsPhotoSource(
            trailPhotos = CommunityTestFixtures.sampleCommonsPhotos(localFilePath = stagedPhoto.absolutePath)
        )
    }

    private data class PreviewTestHarness(
        val trail: app.openhikes.core.model.CuratedTrail,
        val hikeRepo: FakeHikeRepository,
        val highlightState: RouteHighlightState,
        val photosOverlayState: TrailPhotosOverlayState,
        val sessionScope: TestScope,
        val sessionStore: CommunitySessionStore,
        val viewModel: CommunityTrailPreviewViewModel,
        val commonsSource: FakeCommonsPhotoSource
    )

    private companion object {
        const val REPORT_ADDRESS = "reports@example.org"
    }
}
