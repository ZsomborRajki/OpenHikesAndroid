package app.openhikes.feature.trailmaker

import androidx.lifecycle.ViewModelStore
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.CommonsPhotoCredit
import app.openhikes.core.model.CommonsPhotoLicense
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailDraftPlace
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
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
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android ends the screen while a trail is being saved, which holding Back cannot prevent. The save
 * goes on as one piece without it: the hike, its photos, and the stored drawing it was made from,
 * and an editor opened meanwhile starts from what it leaves.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerSaveAfterScreenEndsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val start = TrailWaypoint.at(GeoCoordinate(47.7200, 12.8300), name = "Thumsee", id = "a")
    private val unnamedEnd = TrailWaypoint.at(GeoCoordinate(47.7240, 12.8300), id = "b")
    private val drafts = FakeTrailDraftRepository(StoredTrailDraft(waypoints = listOf(start, unnamedEnd)))
    private val writingHike = CompletableDeferred<Unit>()
    private val hikes = FakeHikeRepository().apply { drawnTrailSaveGate = writingHike }
    private val coordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher))
    private val overlayState = TrailDraftOverlayState()
    private val placesOverlay = TrailPlacesOverlayState()
    private val staging = TemporaryPhotoStaging()
    private val router = FakeTrailLegRouter()
    private var foundPlaces = emptyList<TrailPoint>()
    private val photoSource = FakeCommonsPhotoSource(areaPhotos = listOf(photoOnTheLine))
    private val projections = HoldingDispatcher(testDispatcher)
    private var stopName: String? = null
    private lateinit var latest: TrailMakerViewModel

    /** The hike the editor opened last has for its screen to open. */
    private val savedId: HikeId?
        get() = latest.uiState.value.savedHikeId

    /** The activity a [TrailMakerViewModel] lives in; clearing it is Android ending the screen. */
    private var screen = ViewModelStore()

    @Test
    fun theDrawingOfAHikeAlreadyWrittenIsClearedWithoutTheScreen() = runTest(testDispatcher) {
        save(openMaker())
        assertThat(hikes.hikes.first()).hasSize(1)

        screen.clear()
        writingHike.complete(Unit)
        advanceUntilIdle()

        assertThat(hikes.hikes.first()).hasSize(1)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
        assertThat(savedId).isNull()
        assertThat(overlayState.overlay.value).isNull()
    }

    @Test
    fun anEditorOpenedDuringTheSaveLosesNothingDrawnInIt() = runTest(testDispatcher) {
        save(openMaker())
        screen.clear()

        val reopened = openMaker()
        val next = GeoCoordinate(47.7300, 12.8400)
        requireNotNull(overlayState.interactionHandler).onDropPin(next, legEnds = null)
        reopened.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        writingHike.complete(Unit)
        advanceUntilIdle()
        // The pin waited for the save with the rest of the editor, and its card is open now.
        reopened.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        assertThat(drafts.currentStoredDraft.waypoints.map { it.coordinate }).containsExactly(next)
        assertThat(reopened.uiState.value.rows.count { !it.isOpen }).isEqualTo(1)
        assertThat(hikes.hikes.first()).hasSize(1)
    }

    @Test
    fun aDrawingThatCouldNotBeClearedIsNotSavedAsASecondHikeByTheNextEditor() = runTest(testDispatcher) {
        val saved = saveWithoutClearing()
        // Found only now, and no change to the trail.
        stopName = "Hut"
        val reopened = openMaker()
        assertThat(drafts.currentStoredDraft.waypoints.map { it.name }).containsExactly("Thumsee", "Hut").inOrder()
        reopened.onAction(TrailMakerAction.OpenSaveDialog)
        runCurrent()

        assertThat(reopened.uiState.value.showNameDialog).isFalse()
        assertThat(reopened.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
        reopened.onRetryClose()
        advanceUntilIdle()
        assertThat(savedId).isEqualTo(saved)
        assertThat(hikes.hikes.first()).hasSize(1)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun aDrawingLeftByAHikeDeletedSinceIsSavedAnew() = runTest(testDispatcher) {
        hikes.deleteHike(saveWithoutClearing())

        val reopened = openMaker()
        reopened.onAction(TrailMakerAction.OpenSaveDialog)
        runCurrent()

        assertThat(reopened.uiState.value.showNameDialog).isTrue()
        assertThat(reopened.uiState.value.closeFailure).isNull()
    }

    @Test
    fun aHikeDeletedWhileItsDrawingIsOpenIsNeverAReasonToClearTheDrawing() = runTest(testDispatcher) {
        val saved = saveWithoutClearing()
        val reopened = openMaker()
        reopened.onAction(TrailMakerAction.OpenSaveDialog)
        runCurrent()
        assertThat(reopened.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)

        // From its own screen, opened over Trail Maker by a link.
        hikes.deleteHike(saved)
        reopened.onRetryClose()
        advanceUntilIdle()

        assertThat(savedId).isNull()
        assertThat(drafts.currentStoredDraft.isEmpty).isFalse()
        assertThat(reopened.uiState.value.holdsBack).isFalse()
        assertThat(reopened.uiState.value.showNameDialog).isTrue()
        reopened.onConfirmSave()
        advanceUntilIdle()
        assertThat(savedId).isEqualTo(hikes.hikes.first().single().id)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun aDrawingThatFollowsAPathTheSavedHikeDoesNotIsSavedAsAHikeOfItsOwn() = runTest(testDispatcher) {
        router.handler = { ends, _ ->
            TrailLegRoute.straight(ends, TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE))
        }
        saveWithoutClearing()
        val bend = GeoCoordinate(47.7220, 12.8340)
        router.handler = { ends, _ ->
            TrailLegRoute(listOf(ends.start, bend, ends.end), distanceMeters = 900.0, snap = TrailLegSnap.Snapped)
        }

        val reopened = openMaker()
        save(reopened)
        advanceUntilIdle()

        assertThat(hikes.hikes.first()).hasSize(2)
        val line = requireNotNull(hikes.observeHike(requireNotNull(savedId)).first()).route.map { it.coordinate }
        assertThat(line).containsExactly(start.coordinate, bend, unnamedEnd.coordinate).inOrder()
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun aPlaceFoundSinceTheSaveIsKeptByASaveOfItsOwn() = runTest(testDispatcher) {
        foundPlaces = listOf(hutOnTheLine)
        photoSource.areaPhotos = emptyList()

        val hike = saveAgainAfterASearch()

        assertThat(hike.places.map { it.osm?.elementKey }).containsExactly(hutOnTheLine.osm?.elementKey)
    }

    @Test
    fun aPhotoFoundSinceTheSaveIsKeptByASaveOfItsOwn() = runTest(testDispatcher) {
        val hike = saveAgainAfterASearch()

        assertThat(hike.photos.map { it.license?.sourceUrl })
            .containsExactly(photoOnTheLine.credit.license.sourceUrl)
    }

    @Test
    fun aDrawingWhosePlacesAndPhotosTheHikeHasIsClearedAndNotSavedTwice() = runTest(testDispatcher) {
        foundPlaces = listOf(hutOnTheLine)
        val maker = openMaker()
        searchThisArea()
        save(maker)
        refuseTheClear()
        maker.onAction(TrailMakerAction.DismissCloseFailure)

        maker.onAction(TrailMakerAction.OpenSaveDialog)
        advanceUntilIdle()
        assertThat(maker.uiState.value.showNameDialog).isFalse()
        assertThat(maker.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)
        maker.onRetryClose()
        advanceUntilIdle()

        val hike = hikes.hikes.first().single()
        assertThat(savedId).isEqualTo(hike.id)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun aHikeDeletedWhileItsPhotosAreComparedKeepsTheDrawing() = runTest(testDispatcher) {
        val maker = openMaker()
        searchThisArea()
        save(maker)
        refuseTheClear()

        retryTheClear(maker) { hikes.deleteHike(hikes.hikes.first().single().id) }

        assertTheDrawingIsKept(maker)
    }

    @Test
    fun aPhotoFoundWhileThePhotosAreComparedKeepsTheDrawing() = runTest(testDispatcher) {
        val answering = CompletableDeferred<Unit>()
        val maker = openMaker()
        searchThisArea()
        save(maker)
        refuseTheClear()
        maker.onAction(TrailMakerAction.DismissCloseFailure)
        photoSource.areaPhotos = listOf(anotherPhotoOnTheLine)
        photoSource.beforeAreaAnswer = { answering.await() }
        searchThisArea()
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        advanceUntilIdle()
        assertThat(maker.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.CLEAR_AFTER_SAVE)

        retryTheClear(maker) { answering.complete(Unit) }

        assertTheDrawingIsKept(maker)
    }

    @Test
    fun aSaveRefusedWithoutTheScreenLeavesTheDrawingToSaveAgain() = runTest(testDispatcher) {
        hikes.nextDrawnTrailSaveFailure = IOException("Disk full")
        save(openMaker())
        screen.clear()
        writingHike.complete(Unit)
        advanceUntilIdle()
        assertThat(hikes.hikes.first()).isEmpty()

        save(openMaker())
        advanceUntilIdle()

        assertThat(savedId).isEqualTo(hikes.hikes.first().single().id)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun thePhotosStayUntilTheSaveHasCopiedThemAndGoThen() = runTest(testDispatcher) {
        val maker = openMaker()
        searchThisArea()
        val staged = File(requireNotNull(overlayState.overlay.value?.photoPins?.single()?.coverFilePath))
        save(maker)

        screen.clear()
        advanceUntilIdle()
        assertThat(staged.isFile).isTrue()
        writingHike.complete(Unit)
        advanceUntilIdle()

        assertThat(hikes.drawnTrailCommonsPhotos).hasSize(1)
        assertThat(hikes.drawnTrailCommonsPhotoFilesPresent).isTrue()
        assertThat(staged.exists()).isFalse()
        assertThat(staging.discarded).hasSize(1)
    }

    /** The screen ends during the save, and storage then refuses to clear the drawing. */
    private suspend fun TestScope.saveWithoutClearing(): HikeId {
        val maker = openMaker()
        save(maker)
        // Goes on past the warning, for a test whose leg was refused.
        maker.onAction(TrailMakerAction.SaveWithoutPath)
        runCurrent()
        screen.clear()
        refuseTheClear()
        return hikes.hikes.first().single().id
    }

    private fun TestScope.refuseTheClear() {
        drafts.writeFailure = IOException("Disk full")
        writingHike.complete(Unit)
        advanceUntilIdle()
        drafts.writeFailure = null
        assertThat(drafts.currentStoredDraft.isEmpty).isFalse()
    }

    /** Tries the refused clear again, with [meanwhile] happening while the photos are compared. */
    private suspend fun TestScope.retryTheClear(maker: TrailMakerViewModel, meanwhile: suspend () -> Unit) {
        projections.holdsNext = true
        maker.onRetryClose()
        runCurrent()
        val comparison = requireNotNull(projections.held)
        meanwhile()
        runCurrent()
        comparison.run()
        advanceUntilIdle()
    }

    private fun assertTheDrawingIsKept(maker: TrailMakerViewModel) {
        assertThat(savedId).isNull()
        assertThat(drafts.currentStoredDraft.isEmpty).isFalse()
        assertThat(maker.uiState.value.showNameDialog).isTrue()
    }

    private fun TestScope.searchThisArea() {
        requireNotNull(placesOverlay.claimFor(TrailMakerRoute)?.searchAreaPill).onSearchArea()
        advanceUntilIdle()
    }

    /** Keeps the drawing after a refused clear, searches its area and saves again: the new hike. */
    private suspend fun TestScope.saveAgainAfterASearch(): Hike {
        val maker = openMaker()
        save(maker)
        refuseTheClear()
        maker.onAction(TrailMakerAction.DismissCloseFailure)
        searchThisArea()
        save(maker)
        advanceUntilIdle()
        assertThat(hikes.hikes.first()).hasSize(2)
        assertThat(drafts.currentStoredDraft.isEmpty).isTrue()
        return requireNotNull(hikes.observeHike(requireNotNull(savedId)).first())
    }

    /** Names the trail and saves it, as far as that goes while the hike is still being written. */
    private fun TestScope.save(maker: TrailMakerViewModel) {
        maker.onAction(TrailMakerAction.OpenSaveDialog)
        runCurrent()
        assertThat(maker.uiState.value.showNameDialog).isTrue()
        maker.onConfirmSave()
        runCurrent()
    }

    private fun TestScope.openMaker(): TrailMakerViewModel {
        val camera = MapCameraTracker().apply {
            update(MapCameraState(center = start.coordinate, zoom = SEARCHABLE_ZOOM))
        }
        val maker = TrailMakerViewModel(
            trailDraftRepository = drafts,
            hikeRepository = hikes,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = router,
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(reverseNameProvider = { stopName }),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = overlayState,
            draftWriteCoordinator = coordinator,
            placeSources = TrailMakerPlaceSources(
                trailPointSource = FakeTrailPointSource(placesList = foundPlaces),
                overlayState = placesOverlay,
                cameraTracker = camera,
                commonsPhotoSource = photoSource,
                photoStaging = staging
            ),
            defaultDispatcher = projections
        )
        latest = maker
        screen = ViewModelStore().apply { put("maker", maker) }
        advanceUntilIdle()
        return maker
    }

    /** Keeps the next block it is given in [held], for a test to run when it wants that work to end. */
    private class HoldingDispatcher(private val dispatcher: CoroutineDispatcher) : CoroutineDispatcher() {
        var holdsNext = false
        var held: Runnable? = null
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (holdsNext) {
                holdsNext = false
                held = block
            } else {
                dispatcher.dispatch(context, block)
            }
        }
    }

    private companion object {
        const val SEARCHABLE_ZOOM = 14.0

        val hutOnTheLine = TrailPoint(
            id = "hut",
            hikeId = TrailDraftPlace.UNASSIGNED_HIKE_ID,
            coordinate = GeoCoordinate(47.7230, 12.83001),
            name = "Hut",
            symbol = TrailPlaceSymbol.SHELTER.rawValue,
            osm = TrailPlaceOsm(elementType = "node", elementId = 1L)
        )

        val photoOnTheLine = CommonsTrailPhoto(
            id = "commons-1",
            pageId = 1,
            coordinate = GeoCoordinate(47.7220, 12.83001),
            capturedAtEpochMillis = 1_700_000_000_000L,
            thumbnailUrl = "https://upload.wikimedia.org/thumb/1.jpg",
            credit = CommonsPhotoCredit(
                author = "Clara Berg",
                license = CommonsPhotoLicense(
                    name = "CC BY-SA 4.0",
                    url = "https://creativecommons.org/licenses/by-sa/4.0/",
                    sourceUrl = "https://commons.wikimedia.org/wiki/File:IMG_1.jpg"
                )
            )
        )

        val anotherPhotoOnTheLine = photoOnTheLine.copy(
            id = "commons-2",
            pageId = 2,
            coordinate = GeoCoordinate(47.7225, 12.83001),
            credit = photoOnTheLine.credit.copy(
                license = photoOnTheLine.credit.license.copy(
                    sourceUrl = "https://commons.wikimedia.org/wiki/File:IMG_2.jpg"
                )
            )
        )
    }
}
