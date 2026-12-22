package app.openhikes.feature.community

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPhotoPinItem
import app.openhikes.core.map.MapTrailPhotosOverlay
import app.openhikes.core.map.TrailPhotosClaim
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.CommunityMapRegion
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.model.TrailStopSearchAnswer
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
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
    fun showOnMapFramesTheVisiblePhotoAndOpensItsPinOnThePreviewBeneath() = runTest {
        val harness = createHarness(startPhotoId = first.id)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.publishPreviewPins(photos)
        advanceUntilIdle()

        // Paging only follows the hiker: the map it covers stays where it is.
        harness.viewModel.onSelectPhoto(second.id)
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.currentPhoto?.id).isEqualTo(second.id)
        assertThat(harness.coordinator.pendingCameraCommand.value).isNull()

        harness.viewModel.onShowOnMap()
        advanceUntilIdle()
        val fit = harness.coordinator.pendingCameraCommand.value as MapCameraCommand.FitBounds
        assertThat(fit.bounds).isEqualTo(TrailPhotosOverlayState.photoSpotBounds(second.coordinate))
        assertThat(harness.previewOverlay()?.selectedPin?.contains(second.id)).isTrue()
        assertThat(harness.overlayState.claimFor(harness.viewerKey)).isNull()
        assertThat(harness.viewModel.uiState.value.closesOntoMap).isTrue()

        harness.viewModel.onConsumeCloseOntoMap()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.closesOntoMap).isFalse()
        collector.cancel()
    }

    @Test
    fun aPhotoTurnedToStaysSelectedWhenEarlierOnesLandAndTheFirstIsSelectedOnceItIsGone() = runTest {
        val harness = createHarness(startPhotoId = first.id, previewPhotos = listOf(first, second))
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        advanceUntilIdle()

        // The list lands before the viewer has drawn it, while the hiker turns to the second photo.
        harness.sessionStore.setPreviewPhotos(LISTING_ID, listOf(sameSpotAsSecond, first, second))
        harness.viewModel.onSelectPhoto(second.id)
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.currentPhoto).isEqualTo(second)
        assertThat(harness.viewModel.uiState.value.currentIndex).isEqualTo(2)

        harness.sessionStore.setPreviewPhotos(LISTING_ID, listOf(sameSpotAsSecond, first))
        harness.viewModel.onSelectPhoto(second.id)
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.currentPhoto).isEqualTo(sameSpotAsSecond)
        collector.cancel()
    }

    @Test
    fun photosAtOneSpotOpenThePinTheyShare() = runTest {
        val harness = createHarness(startPhotoId = sameSpotAsSecond.id)
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.publishPreviewPins(photos)
        advanceUntilIdle()
        assertThat(harness.previewOverlay()?.pins).hasSize(2)

        harness.viewModel.onShowOnMap()
        advanceUntilIdle()

        val sharedPin = requireNotNull(harness.previewOverlay()?.selectedPin)
        assertThat(sharedPin.contains(second.id)).isTrue()
        assertThat(sharedPin.contains(sameSpotAsSecond.id)).isTrue()
        collector.cancel()
    }

    @Test
    fun leavingReleasesTheClaimAndLeavesThePreviewPinsAlone() = runTest {
        val harness = createHarness(startPhotoId = first.id)
        val store = ViewModelStore().apply { put("viewer", harness.viewModel) }
        harness.publishPreviewPins(photos)
        advanceUntilIdle()
        assertThat(harness.coordinator.activeClaim.value?.routeKey).isEqualTo(harness.viewerKey)

        store.clear()
        assertThat(harness.overlayState.claimFor(harness.previewKey)?.overlay?.pins).hasSize(2)
        assertThat(harness.coordinator.activeClaim.value?.routeKey).isNotEqualTo(harness.viewerKey)
    }

    @Test
    fun anAreaPhotoFramesItsSpotWithoutTouchingTrailPins() = runTest {
        val harness = createHarness(startPhotoId = first.id, ownerKey = CommunitySessionStore.AREA_OWNER_KEY)
        harness.publishPreviewPins(photos)
        advanceUntilIdle()

        harness.viewModel.onShowOnMap()
        advanceUntilIdle()

        // An area photo's pin is its Commons card, which the route turns to; no trail pin opens.
        assertThat(harness.previewOverlay()?.selectedPinId).isNull()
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

    private fun createHarness(
        startPhotoId: String,
        ownerKey: String = LISTING_ID,
        previewPhotos: List<CommonsTrailPhoto> = photos
    ): ViewerHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = CommunitySessionStore(
            context = context,
            curatedTrailSource = FakeCuratedTrailSource(),
            commonsPhotoSource = FakeCommonsPhotoSource(),
            stopPlaceSearchSource = object : StopPlaceSearchSource {
                override suspend fun search(query: String, biasRegion: CommunityMapRegion?): TrailStopSearchAnswer =
                    TrailStopSearchAnswer.Failed(MapSearchFailureReason.NO_RESULTS)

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
                    overlay = MapTrailPhotosOverlay(pins = pins)
                )
            )
        }

        fun previewOverlay(): MapTrailPhotosOverlay? = overlayState.claimFor(previewKey)?.overlay
    }

    private companion object {
        const val LISTING_ID = "curated:4811001"
        const val SAME_SPOT_PAGE_ID = 9_101

        /** The first sample photo's credit, its page, then its license's link. */
        const val FIRST_CREDIT = "Photo by Clara Berg · CC BY-SA 4.0\n" +
            "https://commons.wikimedia.org/wiki/File:Gorge.jpg\n" +
            "https://creativecommons.org/licenses/by-sa/4.0/"
        val PICTURE_BYTES = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 4, 5, 6)
    }
}
