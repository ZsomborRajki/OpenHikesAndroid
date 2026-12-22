package app.openhikes.feature.community

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.CuratedTrailNotice
import app.openhikes.core.model.CuratedTrailOutage
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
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
    fun showsACompletedThumbnailAndPinWhileTheEarlierOneIsStillDownloading() = runTest {
        val releaseEarlierPhoto = CompletableDeferred<Unit>()
        val harness = createHarness(configureCommons = {
            trailPhotos = trailPhotos.reversed()
            reportsLandings = true
            afterLanding = { photo -> if (photo.pageId == 9002) releaseEarlierPhoto.await() }
        })
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val route = CommunityTrailPreviewRoute(harness.trail.listingId)

        advanceUntilIdle()

        val partial = harness.viewModel.uiState.value
        assertThat(partial.isSearchingPhotos).isTrue()
        assertThat(partial.pickedPhotoIds).containsExactly("commons:9001", "commons:9002").inOrder()
        assertThat(partial.photos.map { it.pageId }).containsExactly(9002)
        assertThat(harness.sessionStore.photosForOwner(harness.trail.listingId).map { it.pageId }).containsExactly(9002)
        val pins = harness.photosOverlayState.claimFor(route)?.overlay?.pins.orEmpty()
        assertThat(pins.map { it.pin.photo.id }).containsExactly(partial.photos.single().id)

        releaseEarlierPhoto.complete(Unit)
        advanceUntilIdle()

        val finished = harness.viewModel.uiState.value
        assertThat(finished.photos.map { it.pageId }).containsExactly(9001, 9002).inOrder()
        assertThat(finished.pickedPhotoIds).isEmpty()
        assertThat(finished.isSearchingPhotos).isFalse()
        assertThat(harness.photosOverlayState.claimFor(route)?.overlay?.pins).hasSize(2)
        collector.cancel()
    }

    @Test
    fun aPhotoWhoseDownloadFailedKeepsNoPlaceOnceTheSearchIsOver() = runTest {
        val releaseSearch = CompletableDeferred<Unit>()
        val harness = createHarness(configureCommons = {
            undeliveredPhotos = listOf(trailPhotos.first())
            trailPhotos = listOf(trailPhotos.last())
            reportsLandings = true
            afterLanding = { releaseSearch.await() }
        })
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.pickedPhotoIds).hasSize(2)

        releaseSearch.complete(Unit)
        advanceUntilIdle()

        val finished = harness.viewModel.uiState.value
        assertThat(finished.photos.map { it.pageId }).containsExactly(9002)
        assertThat(finished.pickedPhotoIds).isEmpty()
        assertThat(finished.isSearchingPhotos).isFalse()
        collector.cancel()
    }

    @Test
    fun keepsTheCalloutOpenWhenAnotherPhotoJoinsItsPin() = runTest {
        val releaseEarlierPhoto = CompletableDeferred<Unit>()
        val harness = createHarness(configureCommons = {
            val first = trailPhotos.first()
            val second = trailPhotos.last().copy(
                coordinate = first.coordinate,
                distanceAlongRouteMeters = first.distanceAlongRouteMeters
            )
            trailPhotos = listOf(second, first)
            reportsLandings = true
            afterLanding = { photo -> if (photo.id == second.id) releaseEarlierPhoto.await() }
        })
        val route = CommunityTrailPreviewRoute(harness.trail.listingId)

        advanceUntilIdle()

        val claim = requireNotNull(harness.photosOverlayState.claimFor(route))
        val landed = claim.overlay.pins.single().id
        claim.handler?.onTapPhotoPin(landed)
        val selected = requireNotNull(harness.photosOverlayState.claimFor(route)).overlay
        assertThat(selected.selectedPin?.id).isEqualTo(landed)

        releaseEarlierPhoto.complete(Unit)
        advanceUntilIdle()

        val finished = requireNotNull(harness.photosOverlayState.claimFor(route)).overlay
        val group = finished.pins.single()
        assertThat(group.pin.photoIds).containsExactly(group.id, landed).inOrder()
        assertThat(finished.selectedPin).isEqualTo(group)
        assertThat(finished.selectionToken).isEqualTo(selected.selectionToken)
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
    fun directPreviewThatCouldNotAskSaysWhyAndLoadsOnRetry() = runTest {
        val harness = createHarness(
            curatedTrailSource = FakeCuratedTrailSource(trailOutage = CuratedTrailOutage.RATE_LIMITED)
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()

        val failed = harness.viewModel.uiState.value
        assertThat(failed.phase).isEqualTo(CommunityPreviewPhase.FAILED)
        assertThat(failed.failureOutage).isEqualTo(CuratedTrailOutage.RATE_LIMITED)

        harness.curatedSource.trailOutage = CuratedTrailOutage.OFFLINE
        harness.viewModel.onRetry()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.failureOutage).isEqualTo(CuratedTrailOutage.OFFLINE)

        harness.curatedSource.trailOutage = null
        harness.viewModel.onRetry()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityPreviewPhase.FAILED)
        assertThat(harness.viewModel.uiState.value.failureOutage).isNull()

        harness.curatedSource.byRelationId = mapOf(harness.trail.relationId to harness.trail)
        harness.viewModel.onRetry()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityPreviewPhase.LOADED)
        assertThat(harness.viewModel.uiState.value.failureOutage).isNull()
        collector.cancel()
    }

    @Test
    fun listedOnlyRowPinsApproximateLocationRefusesImportWhileUnloadedAndUpgradesOnRetry() = runTest {
        val fullTrail = CommunityTestFixtures.almbachklammTrail()
        val listedOnly = fullTrail.copy(route = emptyList(), distanceMeters = 0.0, trailhead = null)
        val curatedSource = FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(
                trails = listOf(listedOnly),
                isComplete = false,
                outage = CuratedTrailOutage.RATE_LIMITED
            ),
            trailOutage = CuratedTrailOutage.RATE_LIMITED
        )
        val overlayState = CommunityOverlayState()
        val harness = createHarness(
            curatedTrailSource = curatedSource,
            communityOverlayState = overlayState,
            startBrowsingBeforePreview = true
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(overlayState.overlay.value?.pins?.single()?.coordinate).isEqualTo(listedOnly.bounds.center)
        assertThat(harness.sessionStore.snapshot.value.notice)
            .isEqualTo(CuratedTrailNotice.fromOutage(CuratedTrailOutage.RATE_LIMITED, partial = true))
        val failed = harness.viewModel.uiState.value
        assertThat(failed.phase).isEqualTo(CommunityPreviewPhase.FAILED)
        assertThat(failed.failureOutage).isEqualTo(CuratedTrailOutage.RATE_LIMITED)
        assertThat(failed.listing?.title).isEqualTo(fullTrail.title)
        assertThat(failed.listing?.isListedOnly).isTrue()

        harness.viewModel.onImport()
        advanceUntilIdle()
        assertThat(harness.hikeRepo.hikes.first()).isEmpty()

        curatedSource.trailOutage = null
        curatedSource.byRelationId = mapOf(fullTrail.relationId to fullTrail)
        harness.viewModel.onRetry()
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        val loaded = harness.viewModel.uiState.value
        assertThat(loaded.phase).isEqualTo(CommunityPreviewPhase.LOADED)
        assertThat(loaded.route.size).isAtLeast(2)
        assertThat(harness.sessionStore.listingById(fullTrail.listingId)?.hasRoute).isTrue()

        harness.viewModel.onImport()
        advanceUntilIdle()
        assertThat(harness.hikeRepo.hikes.first()).hasSize(1)
        collector.cancel()
    }

    @Test
    fun confirmedAbsentLineOnRetryDropsListedOnlyRowAndPinButRefusalKeepsThem() = runTest {
        val listedOnly = CommunityTestFixtures.almbachklammTrail()
            .copy(route = emptyList(), distanceMeters = 0.0, trailhead = null)
        val curatedSource = FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(
                trails = listOf(listedOnly),
                isComplete = false,
                outage = CuratedTrailOutage.RATE_LIMITED
            ),
            trailOutage = CuratedTrailOutage.RATE_LIMITED
        )
        val overlayState = CommunityOverlayState()
        val harness = createHarness(
            curatedTrailSource = curatedSource,
            communityOverlayState = overlayState,
            startBrowsingBeforePreview = true
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()
        assertThat(harness.sessionStore.listingById(listedOnly.listingId)).isNotNull()
        assertThat(overlayState.overlay.value?.pins).hasSize(1)

        curatedSource.trailOutage = null
        harness.viewModel.onRetry()
        advanceUntilIdle()
        harness.sessionScope.advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.phase).isEqualTo(CommunityPreviewPhase.FAILED)
        assertThat(harness.sessionStore.listingById(listedOnly.listingId)).isNull()
        assertThat(harness.sessionStore.snapshot.value.listings).isEmpty()
        assertThat(overlayState.overlay.value?.pins.orEmpty()).isEmpty()
        collector.cancel()
    }

    private fun createHarness(
        hikeRepo: FakeHikeRepository = FakeHikeRepository(),
        curatedTrailSource: FakeCuratedTrailSource? = null,
        communityOverlayState: CommunityOverlayState = CommunityOverlayState(),
        startBrowsingBeforePreview: Boolean = false,
        configureCommons: FakeCommonsPhotoSource.() -> Unit = {}
    ): PreviewTestHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trail = CommunityTestFixtures.almbachklammTrail()
        val curatedSource = curatedTrailSource ?: FakeCuratedTrailSource(
            trailsOutcome = CuratedTrailOutcome.Trails(listOf(trail)),
            byRelationId = mapOf(trail.relationId to trail)
        )
        val stagedPhoto = java.io.File.createTempFile("commons-preview-test-", ".jpg").apply {
            writeBytes(CommunityTestFixtures.TINY_JPEG_BYTES)
            deleteOnExit()
        }
        val commonsSource = FakeCommonsPhotoSource(
            trailPhotos = CommunityTestFixtures.sampleCommonsPhotos(localFilePath = stagedPhoto.absolutePath)
        ).apply(configureCommons)
        val highlightState = RouteHighlightState()
        val photosOverlayState = TrailPhotosOverlayState()
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = createSessionStore(
            context = context,
            trail = trail,
            curatedSource = curatedSource,
            commonsSource = commonsSource,
            communityOverlayState = communityOverlayState,
            sessionScope = sessionScope
        )
        if (startBrowsingBeforePreview) {
            sessionStore.startBrowsing()
            sessionScope.advanceUntilIdle()
        }
        val viewModel = CommunityTrailPreviewViewModel(
            listingId = trail.listingId,
            context = context,
            sessionStore = sessionStore,
            curatedTrailSource = curatedSource,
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
            curatedSource,
            hikeRepo,
            highlightState,
            photosOverlayState,
            sessionScope,
            sessionStore,
            viewModel
        )
    }

    private fun createSessionStore(
        context: Context,
        trail: app.openhikes.core.model.CuratedTrail,
        curatedSource: FakeCuratedTrailSource,
        commonsSource: FakeCommonsPhotoSource,
        communityOverlayState: CommunityOverlayState,
        sessionScope: TestScope
    ): CommunitySessionStore = CommunitySessionStore(
        context = context,
        curatedTrailSource = curatedSource,
        commonsPhotoSource = commonsSource,
        stopPlaceSearchSource = emptyStopPlaceSearchSource(),
        stagingManager = CommunityStagingManager(context, TestClock(), mainDispatcherRule.testDispatcher),
        mapCameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = trail.pinCoordinate, zoom = 12.5))
        },
        communityOverlayState = communityOverlayState,
        applicationScope = sessionScope.backgroundScope,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )

    private fun emptyStopPlaceSearchSource(): StopPlaceSearchSource = object : StopPlaceSearchSource {
        override suspend fun search(query: String, biasRegion: CommunityMapRegion?): TrailStopSearchAnswer =
            TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)

        override suspend fun reverseName(coordinate: GeoCoordinate): String? = null
        override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = null
    }

    private data class PreviewTestHarness(
        val trail: app.openhikes.core.model.CuratedTrail,
        val curatedSource: FakeCuratedTrailSource,
        val hikeRepo: FakeHikeRepository,
        val highlightState: RouteHighlightState,
        val photosOverlayState: TrailPhotosOverlayState,
        val sessionScope: TestScope,
        val sessionStore: CommunitySessionStore,
        val viewModel: CommunityTrailPreviewViewModel
    )
}
