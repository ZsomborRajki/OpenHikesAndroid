package app.openhikes.feature.trailmaker

import androidx.lifecycle.ViewModelStore
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPlacesClaim
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailDraftPlace
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailPointSearchResult
import app.openhikes.core.model.TrailPointSource
import app.openhikes.core.model.TrailStopPlacementHint
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailTravelMode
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
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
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
 * *Search This Area* in Trail Maker: asked only on a tap, once at a time, about the area on the map;
 * offline said as offline; every place offered as a stop where it stands; and a save that keeps the
 * places the line passes, once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerPlacesViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val south = TrailWaypoint.at(GeoCoordinate(47.7180, 12.8300), name = "Thumsee", id = "a")
    private val aside = TrailWaypoint.at(GeoCoordinate(47.7200, 12.8350), name = "Bench", id = "b")
    private val north = TrailWaypoint.at(GeoCoordinate(47.7220, 12.8300), name = "Viewpoint", id = "c")

    /** Two meters off the way back from [north] to [south]: unnamed, as most springs are. */
    private val spring = place("spring", GeoCoordinate(47.7200, 12.83003), TrailPlaceSymbol.WATER, name = "")

    /** Beside the first leg. */
    private val hut = place("hut", GeoCoordinate(47.71901, 12.8325), TrailPlaceSymbol.SHELTER, name = "Lakeshore Hut")

    /** Across the valley, off every leg. */
    private val summit = place("summit", GeoCoordinate(47.7300, 12.8400), TrailPlaceSymbol.SUMMIT, name = "Kopf")

    private val draftRepository = FakeTrailDraftRepository(
        initialDraft = StoredTrailDraft(waypoints = listOf(south, aside, north))
    )
    private val hikeRepository = FakeHikeRepository()
    private val placesOverlay = TrailPlacesOverlayState()
    private val draftOverlay = TrailDraftOverlayState()
    private val camera = MapCameraTracker().apply {
        update(MapCameraState(center = GeoCoordinate(47.7200, 12.8320), zoom = SEARCHABLE_ZOOM))
    }

    private fun assertRefusedSearchOffersWhatIsHeld(outage: PlaceSearchOutage, notice: TrailPlaceSearchNotice) =
        runTest(testDispatcher) {
            val source = FakeTrailPointSource(
                placesList = listOf(summit),
                cachedList = listOf(hut),
                nextOutage = outage
            )
            val viewModel = openMaker(source)

            tapSearchThisArea()
            advanceUntilIdle()

            assertThat(viewModel.uiState.value.places.notice).isEqualTo(notice)
            assertThat(claim.overlay.candidates.map { it.id }).containsExactly("hut")
        }

    private fun TestScope.openMaker(
        source: TrailPointSource = FakeTrailPointSource(placesList = listOf(hut, spring, summit)),
        draft: FakeTrailDraftRepository = draftRepository,
        settings: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        dispatcher: CoroutineDispatcher = testDispatcher
    ): TrailMakerViewModel {
        val viewModel = TrailMakerViewModel(
            trailDraftRepository = draft,
            hikeRepository = hikeRepository,
            userSettingsRepository = settings,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = FakeTrailLegRouter(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = draftOverlay,
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
            placeSources = TrailMakerPlaceSources(
                source,
                placesOverlay,
                camera,
                FakeCommonsPhotoSource().apply { searchesAreas = false },
                TemporaryPhotoStaging()
            ),
            defaultDispatcher = dispatcher
        )
        advanceUntilIdle()
        return viewModel
    }

    private val claim: TrailPlacesClaim
        get() = requireNotNull(placesOverlay.claimFor(TrailMakerRoute))

    private fun tapSearchThisArea() = requireNotNull(claim.searchAreaPill).onSearchArea()

    @Test
    fun closingBeforeTheFirstStopAsksBeforeDiscardingAFoundPlace() = runTest(testDispatcher) {
        val draft = FakeTrailDraftRepository()
        val maker = openMaker(FakeTrailPointSource(placesList = listOf(hut)), draft)
        tapSearchThisArea()
        advanceUntilIdle()

        maker.onCloseRequested()
        advanceUntilIdle()

        assertThat(maker.uiState.value.showCloseDialog).isTrue()
        assertThat(maker.uiState.value.closeCompleted).isFalse()
        assertThat(draft.currentStoredDraft.waypoints).isEmpty()
        assertThat(draft.currentStoredDraft.places).hasSize(1)
    }

    @Test
    fun nothingIsAskedUntilTheHikerTapsSearchThisArea() = runTest(testDispatcher) {
        val source = FakeTrailPointSource(placesList = listOf(hut, spring, summit))
        val viewModel = openMaker(source)

        assertThat(source.searchCount).isEqualTo(0)
        val pill = requireNotNull(claim.searchAreaPill)
        assertThat(pill.isVisible).isTrue()
        assertThat(pill.isEnabled).isTrue()
        assertThat(claim.overlay.candidates).isEmpty()

        tapSearchThisArea()
        advanceUntilIdle()

        assertThat(source.searchCount).isEqualTo(1)
        assertThat(claim.overlay.candidates.map { it.name }).containsExactly("Lakeshore Hut", "", "Kopf")
        assertThat(claim.overlay.candidates.all { it.isCandidate }).isTrue()
        val places = viewModel.uiState.value.places
        assertThat(places.notice).isNull()
        assertThat(places.rows.map { it.id to it.isOnTheLine })
            .containsExactly("hut" to true, "spring" to false, "summit" to false)
    }

    @Test
    fun aSecondTapWhileOneIsOutAndAPanMeanwhileAskNothingMore() = runTest(testDispatcher) {
        val source = GatedTrailPointSource(answer = listOf(hut))
        val viewModel = openMaker(source)

        tapSearchThisArea()
        advanceUntilIdle()
        assertThat(claim.searchAreaPill?.isSearching).isTrue()
        assertThat(claim.searchAreaPill?.isEnabled).isFalse()
        assertThat(viewModel.uiState.value.places.isSearching).isTrue()

        tapSearchThisArea()
        camera.update(MapCameraState(center = GeoCoordinate(47.7400, 12.8600), zoom = SEARCHABLE_ZOOM))
        advanceUntilIdle()
        assertThat(source.askedAreas).hasSize(1)
        assertThat(source.askedAreas.single().center).isEqualTo(GeoCoordinate(47.7200, 12.8320))

        source.gate.complete(Unit)
        advanceUntilIdle()

        assertThat(source.askedAreas).hasSize(1)
        assertThat(claim.searchAreaPill?.isSearching).isFalse()
        assertThat(claim.overlay.candidates.map { it.id }).containsExactly("hut")
    }

    @Test
    fun switchingEveryKindOffWithdrawsTheSearchStillOut() = runTest(testDispatcher) {
        val source = GatedTrailPointSource(answer = listOf(hut))
        val settings = FakeUserSettingsRepository()
        val viewModel = openMaker(source, settings = settings)
        tapSearchThisArea()
        advanceUntilIdle()
        assertThat(source.running).isEqualTo(1)

        TrailPointQuery.searchableSymbols.forEach { settings.setPlaceSymbolVisible(it, visible = false) }
        advanceUntilIdle()

        assertThat(source.running).isEqualTo(0)
        assertThat(viewModel.uiState.value.places.isSearching).isFalse()
    }

    @Test
    fun anAreaTooWideToAskAboutDimsThePillAndAsksNothing() = runTest(testDispatcher) {
        val source = FakeTrailPointSource(placesList = listOf(hut))
        camera.update(MapCameraState(center = GeoCoordinate(47.7200, 12.8320), zoom = TOO_WIDE_ZOOM))
        val viewModel = openMaker(source)

        assertThat(claim.searchAreaPill?.isEnabled).isFalse()
        assertThat(viewModel.uiState.value.places.canSearchArea).isFalse()
        tapSearchThisArea()
        advanceUntilIdle()

        assertThat(source.searchCount).isEqualTo(0)
    }

    @Test
    fun offlineSaysOfflineAndOffersWhatTheDeviceAlreadyHolds() =
        assertRefusedSearchOffersWhatIsHeld(PlaceSearchOutage.OFFLINE, TrailPlaceSearchNotice.OFFLINE)

    @Test
    fun dataSaverIsNamedAndOffersWhatTheDeviceAlreadyHolds() =
        assertRefusedSearchOffersWhatIsHeld(PlaceSearchOutage.DATA_SAVER, TrailPlaceSearchNotice.DATA_SAVER)

    @Test
    fun anAreaWithNothingMappedSaysSoRatherThanOffline() = runTest(testDispatcher) {
        val viewModel = openMaker(FakeTrailPointSource(placesList = emptyList()))

        tapSearchThisArea()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.places.notice).isEqualTo(TrailPlaceSearchNotice.NOTHING_HERE)
        assertThat(claim.overlay.candidates).isEmpty()
    }

    @Test
    fun aPlacePinAddsAStopNamedAfterItBeforeTheWayBackAndRemovingTheStopBringsThePinBack() = runTest(testDispatcher) {
        val viewModel = openMaker()
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        tapSearchThisArea()
        advanceUntilIdle()

        requireNotNull(claim.handler).onTapCandidatePin("spring")
        advanceUntilIdle()
        val card = requireNotNull(viewModel.uiState.value.placeCard)
        assertThat(card.placeId).isEqualTo("spring")
        assertThat(card.placeSymbol).isEqualTo(TrailPlaceSymbol.WATER)
        assertThat(card.placementHint)
            .isEqualTo(
                TrailStopPlacementHint.Between(fromRole = TrailStopRole.Stop(2), toRole = TrailStopRole.Start)
            )

        viewModel.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.placeCard).isNull()
        assertThat(state.rows.map { it.name }).containsExactly("Thumsee", "Bench", "Viewpoint", "Water").inOrder()
        assertThat(state.returnRow?.isClosed).isTrue()
        assertThat(claim.overlay.candidates.map { it.id }).doesNotContain("spring")

        val added = requireNotNull(state.rows.last().waypointId)
        viewModel.onAction(TrailMakerAction.DeleteStop(added))
        advanceUntilIdle()

        assertThat(claim.overlay.candidates.map { it.id }).contains("spring")
        assertThat(viewModel.uiState.value.returnRow?.isClosed).isTrue()
    }

    @Test
    fun aNamedPlaceListedInTheSheetOpensItsCardAndBecomesAStopOnTheLegItIsBeside() = runTest(testDispatcher) {
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()

        viewModel.onAction(TrailMakerAction.OpenFoundPlace("hut"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.placeCard?.placementHint)
            .isEqualTo(TrailStopPlacementHint.Between(fromRole = TrailStopRole.Start, toRole = TrailStopRole.Stop(1)))
        viewModel.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.rows.map { it.name })
            .containsExactly("Thumsee", "Lakeshore Hut", "Bench", "Viewpoint")
            .inOrder()
    }

    @Test
    fun anAnswerOfOnlyPlacesAlreadyFoundSaysSoRatherThanNothingHere() = runTest(testDispatcher) {
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.notice).isNull()

        tapSearchThisArea()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.places.notice).isEqualTo(TrailPlaceSearchNotice.EVERYTHING_HELD)
        assertThat(claim.overlay.candidates.map { it.id }).containsExactly("hut", "spring", "summit")
    }

    @Test
    fun aSecondTapOnAddStopAfterAPlaceCardClosedLeavesThePinDroppedBeforeItAlone() = runTest(testDispatcher) {
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        val dropped = GeoCoordinate(47.7350, 12.8500)
        requireNotNull(draftOverlay.interactionHandler).onDropPin(dropped, legEnds = null)
        requireNotNull(claim.handler).onTapCandidatePin("summit")
        advanceUntilIdle()

        // A double tap: both land before the card is gone from the screen.
        viewModel.onAction(TrailMakerAction.AddStopFromPlaceCard)
        viewModel.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        val rows = viewModel.uiState.value.rows
        assertThat(rows.map { it.name }).containsExactly("Thumsee", "Bench", "Viewpoint", "Kopf").inOrder()
        assertThat(draftOverlay.overlay.value?.droppedPin?.coordinate).isEqualTo(dropped)
    }

    @Test
    fun saveKeepsThePlacesTheLinePassesOnceAndNoneOfAKindSwitchedOff() = runTest(testDispatcher) {
        val settings = FakeUserSettingsRepository()
        val viewModel = openMakerWith(settings)
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        tapSearchThisArea()
        advanceUntilIdle()
        // Found again: the same places, nothing twice.
        tapSearchThisArea()
        advanceUntilIdle()
        viewModel.onAction(TrailMakerAction.TogglePlaceKind(TrailPlaceSymbol.SHELTER, visible = false))
        advanceUntilIdle()
        assertThat(claim.overlay.candidates.map { it.id }).doesNotContain("hut")

        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        advanceUntilIdle()

        val savedId = requireNotNull(viewModel.uiState.value.savedHikeId)
        val saved = requireNotNull(hikeRepository.observeHike(savedId).first())
        assertThat(saved.places.map { it.osm?.elementKey }).containsExactly(spring.osm?.elementKey)
    }

    @Test
    fun aPeakThatIsAViewpointTooStaysAndIsSavedAsOneWithSummitsSwitchedOff() = runTest(testDispatcher) {
        val peak = hut.copy(
            name = "",
            symbol = TrailPlaceSymbol.SUMMIT.rawValue,
            kinds = listOf(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.VIEWPOINT)
        )
        val viewModel = openMaker(FakeTrailPointSource(placesList = listOf(peak)))
        tapSearchThisArea()
        advanceUntilIdle()
        assertThat(claim.overlay.candidates.single().symbol).isEqualTo(TrailPlaceSymbol.SUMMIT)

        viewModel.onAction(TrailMakerAction.TogglePlaceKind(TrailPlaceSymbol.SUMMIT, visible = false))
        viewModel.onAction(TrailMakerAction.OpenFoundPlace(peak.id))
        advanceUntilIdle()
        assertThat(claim.overlay.candidates.single().symbol).isEqualTo(TrailPlaceSymbol.VIEWPOINT)
        assertThat(viewModel.uiState.value.places.rows.single().symbol).isEqualTo(TrailPlaceSymbol.VIEWPOINT)
        assertThat(viewModel.uiState.value.placeCard?.placeSymbol).isEqualTo(TrailPlaceSymbol.VIEWPOINT)

        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        advanceUntilIdle()
        val savedId = requireNotNull(viewModel.uiState.value.savedHikeId)
        val saved = requireNotNull(hikeRepository.observeHike(savedId).first())
        assertThat(saved.places.single().symbolKind).isEqualTo(TrailPlaceSymbol.VIEWPOINT)
    }

    @Test
    fun foundPlacesComeBackWithTheDrawingAfterTheProcessIsKilled() = runTest(testDispatcher) {
        openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        assertThat(draftRepository.currentStoredDraft.places.map { it.id }).containsExactly("hut", "spring", "summit")

        placesOverlay.clearClaim(TrailMakerRoute)
        val restored = openMaker(source = FakeTrailPointSource(placesList = emptyList()))

        assertThat(claim.overlay.candidates.map { it.id }).containsExactly("hut", "spring", "summit")
        assertThat(restored.uiState.value.rows).hasSize(3)
    }

    @Test
    fun aDrawingWithoutFoundPlacesRestoresWithNone() = runTest(testDispatcher) {
        val viewModel = openMaker()

        assertThat(draftRepository.currentStoredDraft.places).isEmpty()
        assertThat(viewModel.uiState.value.places.rows).isEmpty()
        assertThat(claim.overlay.candidates).isEmpty()
    }

    @Test
    fun leavingTheMakerTakesItsPlacesAndItsPillOffTheMap() = runTest(testDispatcher) {
        val viewModel = openMaker()
        tapSearchThisArea()
        advanceUntilIdle()
        assertThat(placesOverlay.claimFor(TrailMakerRoute)).isNotNull()

        ViewModelStore().apply { put("maker", viewModel) }.clear()

        assertThat(placesOverlay.claimFor(TrailMakerRoute)).isNull()
    }

    @Test
    fun failedPhotosToggleKeepsTheSavedValueAndAllowsRetryOrDismissal() = runTest(testDispatcher) {
        val settings = FakeUserSettingsRepository()
        val viewModel = openMakerWith(settings)
        val initial = settings.currentSettings.trailPhotosShown
        settings.nextWriteFailure = IOException("storage full")
        viewModel.onAction(TrailMakerAction.SetPhotosShown(!initial))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.photoSaveFailed).isTrue()
        assertThat(viewModel.uiState.value.places.photosShown).isEqualTo(initial)

        viewModel.onAction(TrailMakerAction.RetryPlaceKindSaves)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.photoSaveFailed).isFalse()
        assertThat(settings.currentSettings.trailPhotosShown).isEqualTo(!initial)

        settings.nextWriteFailure = IOException("storage full")
        viewModel.onAction(TrailMakerAction.SetPhotosShown(initial))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.photoSaveFailed).isTrue()
        viewModel.onAction(TrailMakerAction.DismissPlaceKindSaveError)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.photoSaveFailed).isFalse()
        assertThat(settings.currentSettings.trailPhotosShown).isEqualTo(!initial)
    }

    @Test
    fun failedPlaceKindToggleSurfacesErrorKeepsSavedPinsAndRecoversOnRetryOrDismiss() = runTest(testDispatcher) {
        val settings = FakeUserSettingsRepository()
        val viewModel = openMakerWith(settings)
        tapSearchThisArea()
        advanceUntilIdle()
        val pinsBefore = claim.overlay.candidates.map { it.id }
        val rowsBefore = viewModel.uiState.value.places.rows.map { it.id }

        settings.nextWriteFailure = IOException("storage full")
        viewModel.onAction(TrailMakerAction.TogglePlaceKind(TrailPlaceSymbol.SHELTER, visible = false))
        advanceUntilIdle()

        val failed = viewModel.uiState.value.places
        assertThat(failed.failedSymbols).containsExactly(TrailPlaceSymbol.SHELTER)
        assertThat(failed.shownSymbols).contains(TrailPlaceSymbol.SHELTER)
        assertThat(failed.rows.map { it.id }).isEqualTo(rowsBefore)
        assertThat(claim.overlay.candidates.map { it.id }).isEqualTo(pinsBefore)

        viewModel.onAction(TrailMakerAction.RetryPlaceKindSaves)
        advanceUntilIdle()

        val retried = viewModel.uiState.value.places
        assertThat(retried.failedSymbols).isEmpty()
        assertThat(retried.shownSymbols).doesNotContain(TrailPlaceSymbol.SHELTER)
        assertThat(claim.overlay.candidates.map { it.id }).doesNotContain("hut")

        settings.nextWriteFailure = IOException("storage full")
        viewModel.onAction(TrailMakerAction.TogglePlaceKind(TrailPlaceSymbol.WATER, visible = false))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.failedSymbols).containsExactly(TrailPlaceSymbol.WATER)

        viewModel.onAction(TrailMakerAction.DismissPlaceKindSaveError)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.failedSymbols).isEmpty()
        assertThat(settings.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.WATER)
    }

    @Test
    fun aSaveKeepsThePlacesOfTheLineItWritesWhileTheRowsAreStillAboutTheOneBefore() = runTest(testDispatcher) {
        val measuring = HoldingDispatcher(testDispatcher)
        val viewModel = openMaker(draft = unshadedDraft(), dispatcher = measuring)
        tapSearchThisArea()
        advanceUntilIdle()
        val rowsBefore = viewModel.uiState.value.places.rows
        assertThat(rowsBefore.map { it.id to it.isOnTheLine })
            .containsExactly("hut" to true, "spring" to false, "summit" to false)

        measuring.holdsNext = true
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        advanceUntilIdle()
        val stale = requireNotNull(measuring.held)
        assertThat(viewModel.uiState.value.places.rows).isEqualTo(rowsBefore)
        viewModel.onAction(TrailMakerAction.OpenSaveDialog)
        viewModel.onConfirmSave()
        advanceUntilIdle()

        val savedId = requireNotNull(viewModel.uiState.value.savedHikeId)
        val saved = requireNotNull(hikeRepository.observeHike(savedId).first())
        assertThat(saved.places.map { it.osm?.elementKey })
            .containsExactly(hut.osm?.elementKey, spring.osm?.elementKey)

        // The drawing is gone, and what was still being measured for it brings no row back.
        stale.run()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.rows).isEmpty()
    }

    @Test
    fun aKindSwitchedOffLeavesTheListWhileTheLineIsStillMeasuredAndTheRestStay() = runTest(testDispatcher) {
        val measuring = HoldingDispatcher(testDispatcher)
        val viewModel = openMaker(draft = unshadedDraft(), dispatcher = measuring)
        tapSearchThisArea()
        advanceUntilIdle()

        measuring.holdsNext = true
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        viewModel.onAction(TrailMakerAction.TogglePlaceKind(TrailPlaceSymbol.SUMMIT, visible = false))
        advanceUntilIdle()

        val meanwhile = viewModel.uiState.value.places
        assertThat(meanwhile.shownSymbols).doesNotContain(TrailPlaceSymbol.SUMMIT)
        assertThat(meanwhile.rows.map { it.id to it.isOnTheLine }).containsExactly("hut" to true, "spring" to false)

        requireNotNull(measuring.held).run()
        advanceUntilIdle()
        val measured = viewModel.uiState.value.places
        assertThat(measured.shownSymbols).isEqualTo(meanwhile.shownSymbols)
        assertThat(measured.rows.map { it.id to it.isOnTheLine })
            .containsExactly("hut" to true, "spring" to true)
            .inOrder()
    }

    @Test
    fun placesOfKindsSwitchedOffAreMeasuredOnlyOnceOneIsSwitchedOnAgain() = runTest(testDispatcher) {
        val measuring = HoldingDispatcher(testDispatcher)
        val viewModel = openMaker(draft = unshadedDraft(), dispatcher = measuring)
        tapSearchThisArea()
        advanceUntilIdle()
        val found = listOf(TrailPlaceSymbol.SHELTER, TrailPlaceSymbol.WATER, TrailPlaceSymbol.SUMMIT)
        found.forEach { viewModel.onAction(TrailMakerAction.TogglePlaceKind(it, visible = false)) }
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.rows).isEmpty()

        measuring.holdsNext = true
        viewModel.onAction(TrailMakerAction.SetReturnsToStart(true))
        advanceUntilIdle()
        assertThat(measuring.held).isNull()

        viewModel.onAction(TrailMakerAction.TogglePlaceKind(TrailPlaceSymbol.WATER, visible = true))
        advanceUntilIdle()
        requireNotNull(measuring.held).run()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.places.rows.map { it.id to it.isOnTheLine })
            .containsExactly("spring" to true)
    }

    /** Drawn for walking, which has no trail shading to work out beside the places. */
    private fun unshadedDraft() = FakeTrailDraftRepository(
        initialDraft = StoredTrailDraft(
            waypoints = listOf(south, aside, north),
            travelMode = TrailTravelMode.WALKING
        )
    )

    private fun TestScope.openMakerWith(settings: FakeUserSettingsRepository): TrailMakerViewModel {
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
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = TrailDraftOverlayState(),
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
            placeSources = TrailMakerPlaceSources(
                FakeTrailPointSource(placesList = listOf(hut, spring, summit)),
                placesOverlay,
                camera,
                FakeCommonsPhotoSource().apply { searchesAreas = false },
                TemporaryPhotoStaging()
            ),
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return viewModel
    }

    /** Holds every answer until [gate] opens, and remembers each area it was asked about. */
    private class GatedTrailPointSource(private val answer: List<TrailPoint>) : TrailPointSource {
        val gate = CompletableDeferred<Unit>()
        val askedAreas = mutableListOf<PlaceSearchArea>()
        var running = 0
            private set
        override val isAvailable: Boolean = true

        override suspend fun places(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>): TrailPointSearchResult {
            askedAreas.add(area)
            running += 1
            try {
                gate.await()
            } finally {
                running -= 1
            }
            return TrailPointSearchResult.Places(answer)
        }
    }

    private fun place(id: String, at: GeoCoordinate, symbol: TrailPlaceSymbol, name: String): TrailPoint = TrailPoint(
        id = id,
        hikeId = TrailDraftPlace.UNASSIGNED_HIKE_ID,
        coordinate = at,
        name = name,
        symbol = symbol.rawValue,
        osm = TrailPlaceOsm(elementType = "node", elementId = id.hashCode().toLong())
    )

    private companion object {
        const val SEARCHABLE_ZOOM = 14.0
        const val TOO_WIDE_ZOOM = 6.0
    }
}
