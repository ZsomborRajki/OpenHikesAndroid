package app.openhikes.feature.trailmaker

import androidx.lifecycle.ViewModelStore
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailDraftFoundPhotos
import app.openhikes.core.model.TrailDraftRefusal
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailDraftRepository
import app.openhikes.core.testing.android.FakeTrailGraphCoverage
import app.openhikes.core.testing.android.FakeTrailStopGround
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.TrailMakerRoute
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Photos in Trail Maker: Commons asked only on the *Search This Area* tap and only with the *Photos*
 * chip on; offline said as such; photos taken at one spot paged on one card; a stop from a photo
 * named by its address rather than a file name; a save that keeps the photos the line passes; and
 * nothing of them left once the hiker turns the chip off or leaves.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerPhotosViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val south = TrailWaypoint.at(GeoCoordinate(47.7180, 12.8300), name = "Thumsee", id = "a")
    private val north = TrailWaypoint.at(GeoCoordinate(47.7220, 12.8300), name = "Viewpoint", id = "c")

    /** On the straight leg from [south] to [north]. */
    private val lakeshore = photo(1, GeoCoordinate(47.7190, 12.83001))

    /** Taken a few meters from each other, across the valley, off the line. */
    private val ridgeA = photo(2, GeoCoordinate(47.7300, 12.8400))
    private val ridgeB = photo(3, GeoCoordinate(47.73003, 12.8400))
    private val ridgeC = photo(4, GeoCoordinate(47.7300, 12.84003))

    private val draftRepository = FakeTrailDraftRepository(
        initialDraft = StoredTrailDraft(waypoints = listOf(south, north))
    )
    private val hikeRepository = FakeHikeRepository()
    private val placesOverlay = TrailPlacesOverlayState()
    private val draftOverlay = TrailDraftOverlayState()
    private val staging = TemporaryPhotoStaging()
    private val settings = FakeUserSettingsRepository()
    private val camera = MapCameraTracker().apply {
        update(MapCameraState(center = GeoCoordinate(47.7200, 12.8320), zoom = SEARCHABLE_ZOOM))
    }
    private val photos = FakeCommonsPhotoSource(areaPhotos = listOf(lakeshore, ridgeA, ridgeB, ridgeC))
    private val places = FakeTrailPointSource(placesList = emptyList())
    private var stopGround = FakeTrailStopGround()

    private fun TestScope.openMaker(dispatcher: CoroutineDispatcher = testDispatcher): TrailMakerViewModel {
        val viewModel = TrailMakerViewModel(
            trailDraftRepository = draftRepository,
            hikeRepository = hikeRepository,
            userSettingsRepository = settings,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = FakeTrailLegRouter(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            trailStopGround = stopGround,
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = draftOverlay,
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
            placeSources = TrailMakerPlaceSources(places, placesOverlay, camera, photos, staging),
            defaultDispatcher = dispatcher
        )
        advanceUntilIdle()
        return viewModel
    }

    private val claim: TrailPlacesClaim
        get() = requireNotNull(placesOverlay.claimFor(TrailMakerRoute))

    private fun tapSearchThisArea() = requireNotNull(claim.searchAreaPill).onSearchArea()

    private val photoPins
        get() = draftOverlay.overlay.value?.photoPins.orEmpty()

    @Test
    fun commonsIsAskedOnlyOnTheTapAndItsPhotosLandAsOnePinPerSpot() = runTest(testDispatcher) {
        val viewModel = openMaker()

        assertThat(photos.areaRequests).isEmpty()
        assertThat(viewModel.uiState.value.places.photosAvailable).isTrue()
        assertThat(viewModel.uiState.value.places.photosShown).isTrue()

        tapSearchThisArea()
        advanceUntilIdle()

        assertThat(photos.areaRequests).hasSize(1)
        assertThat(photos.areaRequests.single().center).isEqualTo(GeoCoordinate(47.7200, 12.8320))
        assertThat(photoPins.map { it.count }).containsExactly(1, 3)
        assertThat(photoPins.all { it.coverFilePath != null }).isTrue()
        assertThat(photoPins.first { it.count == 1 }.spokenLabel).isEqualTo("Photo by Clara Berg · CC BY-SA 4.0")
        assertThat(photoPins.first { it.count == 3 }.spokenLabel).isEqualTo("3 photos")
        val rows = viewModel.uiState.value.places.photoRows
        assertThat(rows.map { it.count to it.isOnTheLine }).containsExactly(1 to true, 3 to false)
        assertThat(viewModel.uiState.value.places.notice).isNull()
    }

    @Test
    fun aPhotoANewerSearchPushesOutLosesItsRowBeforeTheOthersAreMeasured() = runTest(testDispatcher) {
        val measuring = HoldingDispatcher(testDispatcher)
        val viewModel = openMaker(dispatcher = measuring)
        tapSearchThisArea()
        advanceUntilIdle()
        val coversAtFirst = viewModel.uiState.value.places.photoRows.map { it.coverPhotoId }
        assertThat(coversAtFirst).containsExactly(lakeshore.id, ridgeA.id).inOrder()

        // One more than fits beside the four held, so the oldest goes.
        val elsewhere = List(TrailDraftFoundPhotos.MAXIMUM_HELD - 3) { index ->
            photo(pageId = 100 + index, at = GeoCoordinate(47.7600 + index * 0.001, 12.8600))
        }
        val gate = CompletableDeferred<Unit>()
        photos.areaPhotos = elsewhere
        photos.beforeAreaAnswer = { gate.await() }
        tapSearchThisArea()
        advanceUntilIdle()
        // The places have answered, so what runs in the background next is the photos' measurement.
        measuring.holdsNext = true
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(photoPins).hasSize(1 + elsewhere.size)
        assertThat(viewModel.uiState.value.places.photoRows.map { it.coverPhotoId to it.isOnTheLine })
            .containsExactly(ridgeA.id to false)

        requireNotNull(measuring.held).run()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.photoRows.map { it.coverPhotoId })
            .containsExactlyElementsIn(listOf(ridgeA.id) + elsewhere.map { it.id })
            .inOrder()
    }

    @Test
    fun aSecondTapWhileTheFirstIsOutAsksNothingMore() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        photos.beforeAreaAnswer = { gate.await() }
        val viewModel = openMaker()

        tapSearchThisArea()
        advanceUntilIdle()
        assertThat(claim.searchAreaPill?.isSearching).isTrue()
        assertThat(viewModel.uiState.value.places.isSearching).isTrue()
        tapSearchThisArea()
        advanceUntilIdle()
        assertThat(photos.areaRequests).hasSize(1)
        assertThat(places.searchCount).isEqualTo(1)

        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(claim.searchAreaPill?.isSearching).isFalse()
        assertThat(photoPins).hasSize(2)
    }

    @Test
    fun withThePhotosChipOffCommonsIsNeverAskedAndThePhotosAndTheirFilesGo() = runTest(testDispatcher) {
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        val staged = requireNotNull(photoPins.first().coverFilePath)

        viewModel.onAction(TrailMakerAction.SetPhotosShown(false))
        advanceUntilIdle()

        assertThat(settings.currentSettings.trailPhotosShown).isFalse()
        assertThat(viewModel.uiState.value.places.photosShown).isFalse()
        assertThat(photoPins).isEmpty()
        assertThat(viewModel.uiState.value.places.photoRows).isEmpty()
        assertThat(File(staged).exists()).isFalse()
        assertThat(staging.discarded).hasSize(1)

        tapSearchThisArea()
        advanceUntilIdle()
        assertThat(photos.areaRequests).hasSize(1)
        assertThat(places.searchCount).isEqualTo(2)
    }

    @Test
    fun photosThatCouldNotBeAskedSayCommonsWasOfflineNotOpenStreetMap() = runTest(testDispatcher) {
        photos.areaOutage = PlaceSearchOutage.OFFLINE
        val viewModel = openMaker()

        tapSearchThisArea()
        advanceUntilIdle()

        // OpenStreetMap answered this tap; only Commons was out of reach.
        assertThat(viewModel.uiState.value.places.notice).isEqualTo(TrailPlaceSearchNotice.PHOTOS_OFFLINE)
        assertThat(photoPins).isEmpty()
    }

    @Test
    fun photosFoundWhereNoPlaceIsMappedAreNotNothing() = runTest(testDispatcher) {
        val viewModel = openMaker()

        tapSearchThisArea()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.places.notice).isNull()

        photos.areaPhotos = emptyList()
        camera.update(MapCameraState(center = GeoCoordinate(47.7600, 12.8600), zoom = SEARCHABLE_ZOOM))
        tapSearchThisArea()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.places.notice).isEqualTo(TrailPlaceSearchNotice.NOTHING_HERE)
        // The photos found before stay on the map.
        assertThat(photoPins).hasSize(2)
    }

    @Test
    fun aPinOfPhotosTakenAtOneSpotOpensACardThatPagesThroughThem() = runTest(testDispatcher) {
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        val group = photoPins.first { it.count == 3 }

        requireNotNull(draftOverlay.interactionHandler).onTapPhotoPin(group.groupId)
        advanceUntilIdle()

        val card = requireNotNull(viewModel.uiState.value.placeCard)
        val photo = requireNotNull(card.photo)
        assertThat(photo.photoId).isEqualTo(ridgeA.id)
        assertThat(photo.position to photo.count).isEqualTo(1 to 3)
        assertThat(photo.previousPhotoId).isNull()
        assertThat(photo.credit).isEqualTo(ridgeA.credit)
        assertThat(card.nameForStop).isEmpty()

        viewModel.onAction(TrailMakerAction.OpenFoundPhoto(requireNotNull(photo.nextPhotoId)))
        advanceUntilIdle()

        val next = requireNotNull(viewModel.uiState.value.placeCard?.photo)
        assertThat(next.photoId).isEqualTo(ridgeB.id)
        assertThat(next.position).isEqualTo(2)
        assertThat(next.previousPhotoId).isEqualTo(ridgeA.id)
        assertThat(next.nextPhotoId).isEqualTo(ridgeC.id)
    }

    @Test
    fun aStopFromAPhotoStandsWhereTheCameraStoodAndIsNamedByItsAddress() = runTest(testDispatcher) {
        stopGround = FakeTrailStopGround(isAvailable = true, placeNameProvider = { "Ridge Path" })
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()

        viewModel.onAction(TrailMakerAction.OpenFoundPhoto(ridgeA.id))
        advanceUntilIdle()
        viewModel.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.placeCard).isNull()
        assertThat(state.rows.map { it.name }).containsExactly("Thumsee", "Viewpoint", "Ridge Path").inOrder()
        assertThat(draftRepository.currentStoredDraft.waypoints.last().coordinate).isEqualTo(ridgeA.coordinate)
        // The photo stays on the map: it is still a photo of the area.
        assertThat(photoPins).hasSize(2)
    }

    @Test
    fun saveKeepsThePhotosTheLinePassesWithTheirCredit() = runTest(testDispatcher) {
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        val staged = requireNotNull(photoPinFile(lakeshore.pageId))

        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.savedHikeId).isNotNull()
        val kept = hikeRepository.drawnTrailCommonsPhotos
        assertThat(kept.map { it.pageId }).containsExactly(lakeshore.pageId)
        assertThat(kept.single().credit).isEqualTo(lakeshore.credit)
        assertThat(kept.single().distanceAlongRouteMeters).isNotNull()
        assertThat(kept.single().localFilePath).isEqualTo(staged)
        // The files were there while the save copied them, and go once it has.
        assertThat(hikeRepository.drawnTrailCommonsPhotoFilesPresent).isTrue()
        assertThat(File(staged).exists()).isFalse()
    }

    @Test
    fun aSaveThatFailsKeepsThePhotosAndTheirFilesForTheNextTry() = runTest(testDispatcher) {
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        val staged = requireNotNull(photoPinFile(lakeshore.pageId))
        hikeRepository.nextDrawnTrailSaveFailure = IOException("disk full")

        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.refusal).isEqualTo(TrailDraftRefusal.NOT_SAVED)
        assertThat(File(staged).isFile).isTrue()
        assertThat(photoPins).isNotEmpty()
        assertThat(staging.discarded).isEmpty()
    }

    @Test
    fun saveWithThePhotosChipOffKeepsNone() = runTest(testDispatcher) {
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        viewModel.onAction(TrailMakerAction.SetPhotosShown(false))
        advanceUntilIdle()

        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        advanceUntilIdle()

        assertThat(hikeRepository.drawnTrailCommonsPhotos).isEmpty()
    }

    @Test
    fun photosAreNotKeptWithTheDrawingSoAKilledProcessComesBackWithoutThem() = runTest(testDispatcher) {
        openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        assertThat(photoPins).isNotEmpty()

        placesOverlay.clearClaim(TrailMakerRoute)
        draftOverlay.clear()
        val restored = openMaker()

        assertThat(photoPins).isEmpty()
        assertThat(restored.uiState.value.places.photoRows).isEmpty()
        assertThat(photos.areaRequests).hasSize(1)
    }

    @Test
    fun leavingTheMakerTakesThePhotosOffTheMapAndDeletesTheirFiles() = runTest(testDispatcher) {
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        val staged = requireNotNull(photoPins.first().coverFilePath)

        ViewModelStore().apply { put("maker", viewModel) }.clear()

        assertThat(File(staged).exists()).isFalse()
        assertThat(staging.discarded).hasSize(1)
        assertThat(draftOverlay.overlay.value?.photoPins.orEmpty()).isEmpty()
    }

    private fun photoPinFile(pageId: Int): String? =
        staging.root.walkTopDown().firstOrNull { it.name == "area-$pageId.jpg" }?.absolutePath

    private fun photo(pageId: Int, at: GeoCoordinate) = CommonsTrailPhoto(
        id = "commons-$pageId",
        pageId = pageId,
        coordinate = at,
        capturedAtEpochMillis = 1_700_000_000_000L,
        thumbnailUrl = "https://upload.wikimedia.org/thumb/$pageId.jpg",
        credit = CommonsPhotoCredit(
            author = "Clara Berg",
            license = CommonsPhotoLicense(
                name = "CC BY-SA 4.0",
                url = "https://creativecommons.org/licenses/by-sa/4.0/",
                sourceUrl = "https://commons.wikimedia.org/wiki/File:IMG_$pageId.jpg"
            )
        )
    )

    private companion object {
        const val SEARCHABLE_ZOOM = 14.0
    }
}
