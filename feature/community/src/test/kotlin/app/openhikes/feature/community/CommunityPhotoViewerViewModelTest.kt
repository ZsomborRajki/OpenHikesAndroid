package app.openhikes.feature.community

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.MergedCommunityNearbyRepository
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPhotoPinItem
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.TrailPhotosClaim
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityCloudConfig
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.model.TrailStopSearchResult
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakePublishedHikeSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.PublishedHikeFixtures
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeCommunityBlockListRepository
import app.openhikes.core.testing.android.FakePhotoShareRepository
import app.openhikes.core.ui.navigation.CommunityPhotoViewerRoute
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommunityPhotoViewerViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val sample = CommunityTestFixtures.sampleCommonsPhotos()
    private val first = sample[0]
    private val second = sample[1]
    private val sameSpotAsSecond = second.copy(
        id = CommonsTrailPhoto.idForPage(SAME_SPOT_PAGE_ID),
        pageId = SAME_SPOT_PAGE_ID
    )
    private val photos = listOf(first, second, sameSpotAsSecond)

    @Test
    fun showOnMapSelectsThePinOfTheVisiblePageAndPagingMovesItWithoutZooming() = runTest {
        val harness = createHarness(startPhotoId = first.id)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.publishPreviewPins(photos)
        advanceUntilIdle()

        assertThat(harness.viewerOverlay()?.pins?.map { it.id }).containsExactlyElementsIn(harness.previewPinIds())
        assertThat(harness.viewerOverlay()?.selectedPinId).isNull()

        harness.viewModel.onShowOnMap()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.isMapRevealed).isTrue()
        assertThat(harness.viewerOverlay()?.selectedPin?.contains(first.id)).isTrue()
        assertThat(harness.coordinator.pendingCameraCommand.value).isInstanceOf(MapCameraCommand.FitBounds::class.java)

        harness.viewModel.onStepNext()
        advanceUntilIdle()
        assertThat(harness.viewerOverlay()?.selectedPin?.contains(second.id)).isTrue()
        val move = harness.coordinator.pendingCameraCommand.value as MapCameraCommand.MoveTo
        assertThat(move.center).isEqualTo(second.coordinate)
        assertThat(move.zoom).isNull()

        harness.viewModel.onSelectIndex(0)
        advanceUntilIdle()
        assertThat(harness.viewerOverlay()?.selectedPin?.contains(first.id)).isTrue()
        assertThat((harness.coordinator.pendingCameraCommand.value as MapCameraCommand.MoveTo).center)
            .isEqualTo(first.coordinate)

        harness.viewModel.onTapSurface()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.isMapRevealed).isFalse()
        assertThat(harness.viewModel.uiState.value.pendingExpandFullHeightToken).isGreaterThan(0L)
        assertThat(harness.viewerOverlay()?.selectedPinId).isNull()

        // Paging with the gallery raised leaves the map alone.
        val commandBefore = harness.coordinator.pendingCameraCommand.value
        harness.viewModel.onStepNext()
        advanceUntilIdle()
        assertThat(harness.viewerOverlay()?.selectedPinId).isNull()
        assertThat(harness.coordinator.pendingCameraCommand.value).isEqualTo(commandBefore)
        collector.cancel()
    }

    @Test
    fun aPinLandingAfterShowOnMapOpensWhenItArrives() = runTest {
        val harness = createHarness(startPhotoId = second.id)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.publishPreviewPins(listOf(first))
        harness.sessionStore.setPreviewPhotos(LISTING_ID, listOf(first, second))
        advanceUntilIdle()

        harness.viewModel.onShowOnMap()
        advanceUntilIdle()
        assertThat(harness.viewerOverlay()?.selectedPinId).isNull()

        harness.publishPreviewPins(listOf(first, second))
        advanceUntilIdle()
        assertThat(harness.viewerOverlay()?.pins).hasSize(2)
        assertThat(harness.viewerOverlay()?.selectedPin?.contains(second.id)).isTrue()
        collector.cancel()
    }

    @Test
    fun aLatePinDoesNotOverrideAPinTheHikerOpenedOrClosedMeanwhile() = runTest {
        val harness = createHarness(startPhotoId = second.id)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.publishPreviewPins(listOf(first))
        advanceUntilIdle()
        harness.viewModel.onShowOnMap()
        advanceUntilIdle()

        val firstPin = requireNotNull(harness.viewerOverlay()?.pins?.single())
        harness.viewerHandler().onTapPhotoPin(firstPin.id)
        advanceUntilIdle()
        harness.publishPreviewPins(listOf(first, second))
        advanceUntilIdle()
        assertThat(harness.viewerOverlay()?.selectedPinId).isEqualTo(firstPin.id)

        harness.viewerHandler().onDismissPhotoCallout()
        advanceUntilIdle()
        harness.publishPreviewPins(photos)
        advanceUntilIdle()
        assertThat(harness.viewerOverlay()?.selectedPinId).isNull()
        collector.cancel()
    }

    @Test
    fun photosAtOneSpotShareAPinAndItsPictureKeepsTheGalleryOnTheVisiblePhoto() = runTest {
        val harness = createHarness(startPhotoId = sameSpotAsSecond.id)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.publishPreviewPins(photos)
        advanceUntilIdle()
        assertThat(harness.viewerOverlay()?.pins).hasSize(2)

        harness.viewModel.onShowOnMap()
        advanceUntilIdle()
        val sharedPin = requireNotNull(harness.viewerOverlay()?.selectedPin)
        assertThat(sharedPin.contains(second.id)).isTrue()
        assertThat(sharedPin.contains(sameSpotAsSecond.id)).isTrue()

        harness.viewModel.onStepPrevious()
        advanceUntilIdle()
        assertThat(harness.viewerOverlay()?.selectedPinId).isEqualTo(sharedPin.id)

        harness.viewModel.onStepNext()
        advanceUntilIdle()
        // The shared pin's picture shows its first photo, but the gallery stays on the one in view.
        harness.viewerHandler().onTapPhotoCallout(sharedPin.pin.photo.id)
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.currentPhoto?.id).isEqualTo(sameSpotAsSecond.id)
        assertThat(harness.viewModel.uiState.value.isMapRevealed).isFalse()
        assertThat(harness.viewerOverlay()?.selectedPinId).isNull()
        collector.cancel()
    }

    @Test
    fun anotherPinsPictureReopensTheSameGalleryAtThatPhoto() = runTest {
        val harness = createHarness(startPhotoId = second.id)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.publishPreviewPins(photos)
        advanceUntilIdle()
        harness.viewModel.onShowOnMap()
        advanceUntilIdle()

        val firstPin = requireNotNull(harness.viewerOverlay()?.pins?.first { it.contains(first.id) })
        harness.viewerHandler().onTapPhotoPin(firstPin.id)
        advanceUntilIdle()
        assertThat(harness.viewerOverlay()?.selectedPinId).isEqualTo(firstPin.id)

        harness.viewerHandler().onTapPhotoCallout(first.id)
        advanceUntilIdle()
        val state = harness.viewModel.uiState.value
        assertThat(state.currentPhoto?.id).isEqualTo(first.id)
        assertThat(state.isMapRevealed).isFalse()
        assertThat(state.pendingExpandFullHeightToken).isGreaterThan(0L)
        assertThat(harness.viewerOverlay()?.selectedPinId).isNull()
        // The preview's own pins and selection are untouched.
        assertThat(harness.previewOverlay()?.selectedPinId).isNull()
        collector.cancel()
    }

    @Test
    fun thumbnailsComeFromThePreviewAndLeavingWithdrawsThePinsAndClaim() = runTest {
        val harness = createHarness(startPhotoId = first.id)
        val store = ViewModelStore().apply { put("viewer", harness.viewModel) }
        harness.publishPreviewPins(photos)
        advanceUntilIdle()
        harness.viewModel.onShowOnMap()
        advanceUntilIdle()
        assertThat(harness.coordinator.activeClaim.value?.routeKey).isEqualTo(harness.viewerKey)

        val pinPhoto = requireNotNull(harness.viewerOverlay()?.pins?.first()?.pin?.photo)
        assertThat(harness.viewerHandler().loadThumbnailBytes(pinPhoto)).isEqualTo(THUMBNAIL_BYTES)

        store.clear()
        assertThat(harness.overlayState.claimFor(harness.viewerKey)).isNull()
        assertThat(harness.overlayState.claimFor(harness.previewKey)).isNotNull()
        assertThat(harness.coordinator.activeClaim.value?.routeKey).isNotEqualTo(harness.viewerKey)
    }

    @Test
    fun areaPhotosAreNotMirroredBecauseTheirPinsAlreadyStandOnTheMap() = runTest {
        val harness = createHarness(startPhotoId = first.id, ownerKey = CommunitySessionStore.AREA_OWNER_KEY)
        harness.publishPreviewPins(photos)
        advanceUntilIdle()
        assertThat(harness.overlayState.claimFor(harness.viewerKey)).isNull()
    }

    @Test
    fun shareHandsOverACopyThatOutlivesTheDownloadAndADoubleTapOpensOneSheet() = runTest {
        val download = temporaryFolder.newFile("commons_9001.jpg").apply { writeBytes(PICTURE_BYTES) }
        val staged = first.copy(localFilePath = download.absolutePath)
        val harness = createHarness(startPhotoId = first.id, previewPhotos = listOf(staged, second))

        harness.viewModel.onShare(staged)
        harness.viewModel.onShare(staged)
        assertThat(harness.viewModel.shareState.value.isPreparing).isTrue()
        advanceUntilIdle()

        val pending = harness.viewModel.shareState.value.pending as CommunityPhotoShare.Picture
        assertThat(harness.shareRepository.requestedCommonsPhotos).containsExactly(staged)
        assertThat(pending.text).isEqualTo(FIRST_CREDIT)
        // Leaving the preview deletes the download; the app the hiker picked reads the copy later.
        download.delete()
        assertThat(pending.prepared.file.readBytes()).isEqualTo(PICTURE_BYTES)

        harness.viewModel.onShareSheetResult(opened = true)
        assertThat(harness.viewModel.shareState.value).isEqualTo(CommunityPhotoShareState())
    }

    @Test
    fun aPictureThatCannotBeFetchedSharesItsCreditAndLinksInstead() = runTest {
        val harness = createHarness(startPhotoId = first.id)

        harness.viewModel.onShare(first)
        advanceUntilIdle()

        assertThat(harness.viewModel.shareState.value.pending).isEqualTo(CommunityPhotoShare.Link(FIRST_CREDIT))
        assertThat(harness.viewModel.shareState.value.hasFailed).isFalse()
    }

    @Test
    fun aFailedCopyOrShareSheetShowsTheFailureUntilDismissed() = runTest {
        val download = temporaryFolder.newFile("commons_9001.jpg").apply { writeBytes(PICTURE_BYTES) }
        val staged = first.copy(localFilePath = download.absolutePath)
        val harness = createHarness(startPhotoId = first.id, previewPhotos = listOf(staged, second))
        harness.shareRepository.failure = IOException("No space left on device")

        harness.viewModel.onShare(staged)
        advanceUntilIdle()
        assertThat(harness.viewModel.shareState.value)
            .isEqualTo(CommunityPhotoShareState(hasFailed = true))
        harness.viewModel.onDismissShareFailure()
        assertThat(harness.viewModel.shareState.value.hasFailed).isFalse()

        harness.shareRepository.failure = null
        harness.viewModel.onShare(staged)
        advanceUntilIdle()
        assertThat(harness.viewModel.shareState.value.pending).isInstanceOf(CommunityPhotoShare.Picture::class.java)
        harness.viewModel.onShareSheetResult(opened = false)
        assertThat(harness.viewModel.shareState.value)
            .isEqualTo(CommunityPhotoShareState(hasFailed = true))
    }

    @Test
    fun aSharedPhotoWithoutItsSpotIsNeverPutOnTheMap() = runTest {
        val unpinned = PublishedHikeFixtures.sunrisePhotos()[1]
        val harness = createHarness(startPhotoId = unpinned.id, previewPhotos = listOf(unpinned))
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()

        harness.viewModel.onShowOnMap()
        advanceUntilIdle()

        assertThat(harness.viewModel.uiState.value.isMapRevealed).isFalse()
        assertThat(harness.coordinator.pendingCameraCommand.value).isNull()
        collector.cancel()
    }

    @Test
    fun blockingWhoAddedThePhotoBlocksThemAndClosesTheGallery() = runTest {
        val added = PublishedHikeFixtures.contributedPhoto(LISTING_ID)
        val blockList = FakeCommunityBlockListRepository()
        val harness = createHarness(startPhotoId = added.id, previewPhotos = listOf(added), blockList = blockList)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()

        harness.viewModel.onBlockSharer()
        advanceUntilIdle()

        assertThat(blockList.current.single().authorId).isEqualTo(PublishedHikeFixtures.CONTRIBUTOR_ID)
        assertThat(harness.viewModel.uiState.value.isClosing).isTrue()
        collector.cancel()
    }

    @Test
    fun aCommonsPhotoOrAHikesOwnPhotoOffersNoBlock() = runTest {
        val own = PublishedHikeFixtures.sunrisePhotos()[0]
        val blockList = FakeCommunityBlockListRepository()
        val harness = createHarness(startPhotoId = own.id, previewPhotos = listOf(own, first), blockList = blockList)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()

        harness.viewModel.onBlockSharer()
        harness.viewModel.onSelectIndex(1)
        harness.viewModel.onBlockSharer()
        advanceUntilIdle()

        assertThat(blockList.current).isEmpty()
        assertThat(harness.viewModel.report()).isNull()
        collector.cancel()
    }

    private fun createHarness(
        startPhotoId: String,
        ownerKey: String = LISTING_ID,
        previewPhotos: List<CommonsTrailPhoto> = photos,
        blockList: FakeCommunityBlockListRepository = FakeCommunityBlockListRepository()
    ): ViewerHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = CommunitySessionStore(
            context = context,
            curatedTrailSource = FakeCuratedTrailSource(),
            nearbyRepository = MergedCommunityNearbyRepository(
                FakeCuratedTrailSource(),
                FakePublishedHikeSource(isConfigured = false),
                FakeCommunityBlockListRepository()
            ),
            commonsPhotoSource = FakeCommonsPhotoSource(),
            stopPlaceSearchSource = object : StopPlaceSearchSource {
                override suspend fun search(
                    query: String,
                    biasBounds: GeoBoundingBox?
                ): Result<List<TrailStopSearchResult>> = Result.success(emptyList())

                override suspend fun reverseName(coordinate: GeoCoordinate): String? = null
                override suspend fun reverseAddress(coordinate: GeoCoordinate): String? = null
            },
            stagingManager = CommunityStagingManager(context, TestClock(), mainDispatcherRule.testDispatcher),
            mapCameraTracker = MapCameraTracker(),
            communityOverlayState = CommunityOverlayState(),
            applicationScope = sessionScope.backgroundScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        sessionStore.setPreviewPhotos(LISTING_ID, previewPhotos)
        val shareRepository = FakePhotoShareRepository(temporaryFolder.newFolder())
        val overlayState = TrailPhotosOverlayState()
        val coordinator = MapClaimCoordinator()
        val viewModel = CommunityPhotoViewerViewModel(
            ownerKey = ownerKey,
            startPhotoId = startPhotoId,
            sessionStore = sessionStore,
            mapClaimCoordinator = coordinator,
            trailPhotosOverlayState = overlayState,
            blockList = blockList,
            cloudConfig = CommunityCloudConfig(apiToken = "test-token", reportAddress = "reports@example.org"),
            photoShareRepository = shareRepository
        )
        return ViewerHarness(
            sessionStore = sessionStore,
            shareRepository = shareRepository,
            overlayState = overlayState,
            coordinator = coordinator,
            viewModel = viewModel,
            viewerKey = CommunityPhotoViewerRoute(ownerKey = ownerKey, startPhotoId = startPhotoId)
        )
    }

    private class ViewerHarness(
        val sessionStore: CommunitySessionStore,
        val shareRepository: FakePhotoShareRepository,
        val overlayState: TrailPhotosOverlayState,
        val coordinator: MapClaimCoordinator,
        val viewModel: CommunityPhotoViewerViewModel,
        val viewerKey: CommunityPhotoViewerRoute
    ) {
        val previewKey = CommunityTrailPreviewRoute(LISTING_ID)

        private val previewHandler = object : TrailPhotosMapInteractionHandler {
            override suspend fun loadThumbnailBytes(photo: HikePhoto): ByteArray = THUMBNAIL_BYTES
        }

        /** Publishes the preview's pins the way the Community preview does, under its own key. */
        fun publishPreviewPins(photos: List<CommonsTrailPhoto>) {
            val hikePhotos = photos.map { photo ->
                HikePhoto(
                    id = photo.id,
                    hikeId = HikeId(LISTING_ID),
                    capturedAtEpochMillis = photo.capturedAtEpochMillis,
                    coordinate = photo.coordinate,
                    importedFromListingId = LISTING_ID
                )
            }
            val pins = PhotoMapPin.pinsFor(hikePhotos).map { pin ->
                MapPhotoPinItem(pin = pin, tintHex = "#2E7D32", spokenLabel = "Photo ${pin.id}")
            }
            overlayState.setClaim(
                TrailPhotosClaim(
                    routeKey = previewKey,
                    overlay = MapTrailPhotosOverlay(pins = pins),
                    handler = previewHandler
                )
            )
        }

        fun previewPinIds(): List<String> = previewOverlay()?.pins?.map { it.id }.orEmpty()

        fun previewOverlay(): MapTrailPhotosOverlay? = overlayState.claimFor(previewKey)?.overlay

        fun viewerOverlay(): MapTrailPhotosOverlay? = overlayState.claimFor(viewerKey)?.overlay

        fun viewerHandler(): TrailPhotosMapInteractionHandler =
            requireNotNull(overlayState.claimFor(viewerKey)?.handler)
    }

    private companion object {
        const val LISTING_ID = "curated:4811001"
        const val SAME_SPOT_PAGE_ID = 9_101

        /** The first sample photo's credit, its page, then its license's link. */
        const val FIRST_CREDIT = "Photo by Clara Berg · CC BY-SA 4.0\n" +
            "https://commons.wikimedia.org/wiki/File:Gorge.jpg\n" +
            "https://creativecommons.org/licenses/by-sa/4.0/"
        val THUMBNAIL_BYTES = byteArrayOf(1, 2, 3)
        val PICTURE_BYTES = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 4, 5, 6)
    }
}
