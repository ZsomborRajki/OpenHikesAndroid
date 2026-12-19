package app.openhikes.feature.trailmaker

import app.openhikes.core.common.storage.LibraryUnavailableException
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.TrailDraftLoadResult
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationSource
import app.openhikes.core.model.RouteShade
import app.openhikes.core.model.StoredTrailDraft
import app.openhikes.core.model.TrailDraftRefusal
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegPath
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailStopSearchResult
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.model.TrailWaypoint
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailLegRouter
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
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
// Formats with ICU, which a plain JVM test does not have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val startCoord = GeoCoordinate(47.7200, 12.8200)
    private val midCoord = GeoCoordinate(47.7240, 12.8260)
    private val endCoord = GeoCoordinate(47.7280, 12.8320)

    private fun createViewModel(
        draftRepository: TrailDraftRepository = FakeTrailDraftRepository(),
        hikeRepository: HikeRepository = FakeHikeRepository(),
        userSettingsRepository: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        firstRunTipsRepository: FakeFirstRunTipsRepository = FakeFirstRunTipsRepository(),
        router: FakeTrailLegRouter = FakeTrailLegRouter(),
        trailGraphProvider: TrailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        routeElevationSource: RouteElevationSource = FakeRouteElevationSource(isAvailable = false),
        searchSource: FakeStopPlaceSearchSource = FakeStopPlaceSearchSource(),
        stopGround: FakeTrailStopGround = FakeTrailStopGround(),
        locationFeed: FakeLocationFeed = FakeLocationFeed(),
        overlayState: TrailDraftOverlayState = TrailDraftOverlayState(),
        claimCoordinator: MapClaimCoordinator = MapClaimCoordinator(),
        appScope: CoroutineScope = CoroutineScope(SupervisorJob() + testDispatcher),
        writeCoordinator: TrailDraftWriteCoordinator = TrailDraftWriteCoordinator(appScope)
    ): TrailMakerViewModel = TrailMakerViewModel(
        trailDraftRepository = draftRepository,
        hikeRepository = hikeRepository,
        userSettingsRepository = userSettingsRepository,
        firstRunTipsRepository = firstRunTipsRepository,
        trailLegRouter = router,
        trailGraphProvider = trailGraphProvider,
        trailGraphCoverage = FakeTrailGraphCoverage(),
        routeElevationSource = routeElevationSource,
        stopPlaceSearchSource = searchSource,
        trailStopGround = stopGround,
        stopWords = EnglishTrailStopWords,
        locationFeed = locationFeed,
        clock = TestClock(1_780_000_000_000L),
        mapClaimCoordinator = claimCoordinator,
        trailDraftOverlayState = overlayState,
        draftWriteCoordinator = writeCoordinator,
        placeSources = dormantPlaceSources(),
        defaultDispatcher = testDispatcher
    )

    @Test
    fun restoresPersistedDraftAndRoutesSnappedLegWithAlternatives() = runTest(testDispatcher) {
        val wp1 = TrailWaypoint.at(startCoord, name = "Thumsee", id = "a")
        val wp2 = TrailWaypoint.at(endCoord, name = "Kaitl", id = "b")
        val draftRepo = FakeTrailDraftRepository(
            initialDraft = StoredTrailDraft(
                waypoints = listOf(wp1, wp2),
                travelMode = TrailTravelMode.HIKING,
                snapsToPaths = true
            )
        )
        val altPath = TrailLegPath(
            listOf(startCoord, GeoCoordinate(47.7290, 12.8190), endCoord),
            distanceMeters = 1_650.0
        )
        val router = FakeTrailLegRouter(
            handler = { _, _ ->
                TrailLegRoute(
                    coordinates = listOf(startCoord, midCoord, endCoord),
                    distanceMeters = 1_300.0,
                    snap = TrailLegSnap.Snapped,
                    alternatives = listOf(altPath)
                )
            }
        )
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = draftRepo, router = router, overlayState = overlayState)
        advanceUntilIdle()

        assertThat(vm.uiState.value.canBeSaved).isTrue()
        assertThat(vm.uiState.value.canSnapToPaths).isTrue()
        assertThat(vm.uiState.value.distanceMeters).isWithin(0.1).of(1_300.0)
        assertThat(overlayState.overlay.value?.legs?.single()?.alternatives).hasSize(1)

        overlayState.interactionHandler?.onChooseAlternative(legIndex = 0, alternativeIndex = 0)
        advanceUntilIdle()
        assertThat(vm.uiState.value.distanceMeters).isWithin(0.1).of(1_650.0)
    }

    @Test
    fun gatesEditingAndDiscardUntilInitialDraftRestoreCompletes() = runTest(testDispatcher) {
        val existingDraft = StoredTrailDraft(
            waypoints = listOf(
                TrailWaypoint.at(startCoord, name = "Thumsee", id = "a"),
                TrailWaypoint.at(endCoord, name = "Kaitl", id = "b")
            ),
            travelMode = TrailTravelMode.HIKING,
            snapsToPaths = true
        )
        val loadGate = CompletableDeferred<Unit>()
        val backing = FakeTrailDraftRepository(initialDraft = existingDraft)
        val delayedRepo = object : TrailDraftRepository by backing {
            override suspend fun loadDraft(): TrailDraftLoadResult {
                loadGate.await()
                return backing.loadDraft()
            }
        }
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = delayedRepo, overlayState = overlayState)
        advanceUntilIdle()

        assertThat(vm.uiState.value.isRestoring).isTrue()
        assertThat(vm.uiState.value.isEditingEnabled).isFalse()

        // Edits, map drops, and close/discard attempts while restoring must not touch the stored draft.
        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onDropPin(midCoord, legEnds = null)
        vm.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.Open(TrailStopRole.Start)))
        vm.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING))
        var closed = false
        vm.onCloseRequested { closed = true }
        vm.onDiscardTrail { closed = true }
        advanceUntilIdle()

        assertThat(closed).isFalse()
        assertThat(vm.uiState.value.stopSearch).isNull()
        assertThat(vm.uiState.value.placeCard).isNull()
        assertThat(backing.currentStoredDraft).isEqualTo(existingDraft)

        // Completing restore enables editing and surfaces the original two stops.
        loadGate.complete(Unit)
        advanceUntilIdle()

        assertThat(vm.uiState.value.isRestoring).isFalse()
        assertThat(vm.uiState.value.isEditingEnabled).isTrue()
        assertThat(vm.uiState.value.rows.mapNotNull { it.waypointId }).containsExactly("a", "b").inOrder()
        assertThat(backing.currentStoredDraft).isEqualTo(existingDraft)
    }

    @Test
    fun reopenedEditorWaitsForPendingDraftWriteFromPreviousEditor() = runTest(testDispatcher) {
        val saveStarted = CompletableDeferred<Unit>()
        val saveGate = CompletableDeferred<Unit>()
        val backing = FakeTrailDraftRepository()
        val delayedRepo = object : TrailDraftRepository by backing {
            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
                saveStarted.complete(Unit)
                saveGate.await()
                return backing.saveDraft(draft)
            }
        }
        val sharedScope = CoroutineScope(SupervisorJob() + testDispatcher)
        val coordinator = TrailDraftWriteCoordinator(sharedScope)
        val firstOverlay = TrailDraftOverlayState()
        val firstVm = createViewModel(
            draftRepository = delayedRepo,
            overlayState = firstOverlay,
            appScope = sharedScope,
            writeCoordinator = coordinator
        )
        advanceUntilIdle()

        // Place a stop in the first editor, starting an async save that is still suspended.
        requireNotNull(firstOverlay.interactionHandler).onDropPin(startCoord, legEnds = null)
        firstVm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        saveStarted.await()

        // Immediately reopen a second editor before the first write completes.
        val secondOverlay = TrailDraftOverlayState()
        val secondVm = createViewModel(
            draftRepository = delayedRepo,
            overlayState = secondOverlay,
            appScope = sharedScope,
            writeCoordinator = coordinator
        )
        advanceUntilIdle()
        assertThat(secondVm.uiState.value.isRestoring).isTrue()

        // Releasing the first editor's write unblocks the second editor with the freshly saved stop.
        saveGate.complete(Unit)
        advanceUntilIdle()

        assertThat(secondVm.uiState.value.isRestoring).isFalse()
        assertThat(secondVm.uiState.value.rows.count { !it.isOpen }).isEqualTo(1)
        assertThat(secondOverlay.overlay.value?.pins?.single()?.coordinate).isEqualTo(startCoord)
    }

    @Test
    fun disablesDraftMutationsWhileSaveIsRunning() = runTest(testDispatcher) {
        val saveStarted = CompletableDeferred<Unit>()
        val saveGate = CompletableDeferred<Unit>()
        val draftRepo = FakeTrailDraftRepository()
        val backingHikes = FakeHikeRepository()
        val delayedHikes = object : HikeRepository by backingHikes {
            override suspend fun saveDrawnTrail(
                title: String,
                distanceMeters: Double,
                route: List<RouteCoordinate>,
                madeOnEpochMillis: Long,
                places: List<TrailPoint>,
                commonsPhotos: List<CommonsTrailPhoto>
            ): Result<Hike> {
                saveStarted.complete(Unit)
                saveGate.await()
                return backingHikes.saveDrawnTrail(
                    title,
                    distanceMeters,
                    route,
                    madeOnEpochMillis,
                    places,
                    commonsPhotos
                )
            }
        }
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(
            draftRepository = draftRepo,
            hikeRepository = delayedHikes,
            overlayState = overlayState
        )
        advanceUntilIdle()

        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        handler.onDropPin(endCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        vm.onAction(TrailMakerAction.OpenSaveDialog)
        vm.onAction(TrailMakerAction.UpdateNameDraft("Two Stop Trail"))
        var savedId: HikeId? = null
        vm.onConfirmSave { savedId = it }
        saveStarted.await()

        assertThat(vm.uiState.value.isSaving).isTrue()
        assertThat(vm.uiState.value.isEditingEnabled).isFalse()

        // Mutations attempted while saving must be rejected so no edits are silently lost on clear.
        handler.onDropPin(midCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        assertThat(handler.onBeginPinDrag(0)).isFalse()
        vm.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.NewStop))
        vm.onAction(TrailMakerAction.DeleteStop(requireNotNull(vm.uiState.value.rows.first().waypointId)))
        assertThat(vm.uiState.value.rows.count { !it.isOpen }).isEqualTo(2)
        assertThat(vm.uiState.value.stopSearch).isNull()
        assertThat(vm.uiState.value.placeCard).isNull()

        saveGate.complete(Unit)
        advanceUntilIdle()

        assertThat(savedId).isNotNull()
        assertThat(draftRepo.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun refusalIsNotRetriedAutomaticallyUntilUserTapsTryAgain() = runTest(testDispatcher) {
        var attempts = 0
        val router = FakeTrailLegRouter(
            handler = { ends, _ ->
                attempts += 1
                if (attempts == 1) {
                    TrailLegRoute.straight(ends, TrailLegSnap.Refused(TrailLegOutage.OFFLINE))
                } else {
                    TrailLegRoute(
                        coordinates = listOf(ends.start, midCoord, ends.end),
                        distanceMeters = 1_400.0,
                        snap = TrailLegSnap.Snapped
                    )
                }
            }
        )
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(router = router, overlayState = overlayState)
        advanceUntilIdle()

        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        handler.onDropPin(endCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        assertThat(attempts).isEqualTo(1)
        assertThat(vm.uiState.value.hasRetryableLegs).isTrue()
        assertThat(vm.uiState.value.worstLegSnap).isEqualTo(TrailLegSnap.Refused(TrailLegOutage.OFFLINE))

        vm.onAction(TrailMakerAction.RetryRefusedLegs)
        advanceUntilIdle()

        assertThat(attempts).isEqualTo(2)
        assertThat(vm.uiState.value.hasRetryableLegs).isFalse()
        assertThat(vm.uiState.value.distanceMeters).isWithin(0.1).of(1_400.0)
    }

    @Test
    fun withNoTrailGraphToReadEitherModeDrawsStraightLinesAndAsksNothing() = runTest(testDispatcher) {
        val router = FakeTrailLegRouter(supportedModes = emptySet())
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(router = router, overlayState = overlayState)
        advanceUntilIdle()

        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        handler.onDropPin(endCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        vm.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING))
        advanceUntilIdle()

        assertThat(vm.uiState.value.travelMode).isEqualTo(TrailTravelMode.WALKING)
        assertThat(vm.uiState.value.canBeSaved).isTrue()
        assertThat(vm.uiState.value.canSnapToPaths).isFalse()
        // Nothing was asked, so nothing is claimed: no route, and no notice of a failed one.
        assertThat(vm.uiState.value.worstLegSnap).isNull()
        assertThat(router.requestedLegs).isEmpty()
        assertThat(overlayState.overlay.value?.legs?.single()?.snap).isEqualTo(TrailLegSnap.Freehand)
    }

    @Test
    fun stopSearchRecordsRecentAndSupportsMyLocationPick() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val searchResult = TrailStopSearchResult(
            id = "res-1",
            name = "Thumsee Trailhead",
            subtitle = "Bad Reichenhall",
            coordinate = startCoord
        )
        val searchSource = FakeStopPlaceSearchSource(
            searchResults = { Result.success(listOf(searchResult)) }
        )
        val locationFeed = FakeLocationFeed().apply {
            setPermission(LocationPermissionStatus.GRANTED_FINE)
            lastKnownCoordinateOverride = endCoord
        }
        val vm = createViewModel(
            draftRepository = draftRepo,
            searchSource = searchSource,
            locationFeed = locationFeed
        )
        advanceUntilIdle()

        vm.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.Open(TrailStopRole.Start)))
        vm.onAction(TrailMakerAction.UpdateSearchQuery("Thumsee"))
        advanceTimeBy(300L)
        advanceUntilIdle()
        assertThat(vm.uiState.value.stopSearch?.results).containsExactly(searchResult)

        vm.onAction(TrailMakerAction.PickSearchResult(searchResult))
        advanceUntilIdle()
        assertThat(vm.uiState.value.stopSearch).isNull()
        assertThat(draftRepo.recentStops.first().map { it.name }).containsExactly("Thumsee Trailhead")

        vm.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.Open(TrailStopRole.End)))
        assertThat(vm.uiState.value.stopSearch?.myLocationAvailable).isTrue()
        vm.onAction(TrailMakerAction.PickMyLocation)
        advanceUntilIdle()

        assertThat(vm.uiState.value.canBeSaved).isTrue()
        assertThat(vm.uiState.value.rows.count { !it.isOpen }).isEqualTo(2)
    }

    @Test
    fun stopSearchObtainsOneShotAndLiveLocationFixesWhenCacheIsEmpty() = runTest(testDispatcher) {
        val oneShotDeferred = CompletableDeferred<GeoCoordinate?>()
        val locationFeed = FakeLocationFeed().apply {
            setPermission(LocationPermissionStatus.GRANTED_FINE)
            lastKnownCoordinateOverride = null
            currentCoordinateProvider = { oneShotDeferred.await() }
        }
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(locationFeed = locationFeed, overlayState = overlayState)
        advanceUntilIdle()

        // First search: cache is empty, one-shot fix resolves while search is open.
        vm.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.Open(TrailStopRole.Start)))
        assertThat(vm.uiState.value.stopSearch?.myLocationAvailable).isFalse()
        assertThat(vm.uiState.value.stopSearch?.myLocationDenied).isFalse()

        oneShotDeferred.complete(startCoord)
        advanceUntilIdle()
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(1)
        assertThat(vm.uiState.value.stopSearch?.myLocationAvailable).isTrue()

        vm.onAction(TrailMakerAction.PickMyLocation)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.pins?.single()?.coordinate).isEqualTo(startCoord)

        // Second search: one-shot returns null, then a live fix arrives while search stays open.
        locationFeed.currentCoordinateProvider = { null }
        vm.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.Open(TrailStopRole.End)))
        advanceUntilIdle()
        assertThat(vm.uiState.value.stopSearch?.myLocationAvailable).isFalse()

        locationFeed.emitFix(
            LocationFix(
                latitude = endCoord.latitude,
                longitude = endCoord.longitude,
                timestampEpochMillis = 1_780_000_005_000L,
                horizontalAccuracyMeters = 5.0
            )
        )
        advanceUntilIdle()
        assertThat(vm.uiState.value.stopSearch?.myLocationAvailable).isTrue()

        vm.onAction(TrailMakerAction.PickMyLocation)
        advanceUntilIdle()
        assertThat(overlayState.overlay.value?.pins?.map { it.coordinate })
            .containsExactly(startCoord, endCoord)
            .inOrder()
    }

    @Test
    fun droppedPinCardSupportsAddRemoveAndPinDragUpdatesCoordinates() = runTest(testDispatcher) {
        val searchSource = FakeStopPlaceSearchSource(
            reverseAddressProvider = { "Thumsee 1, 83435 Bad Reichenhall" }
        )
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(searchSource = searchSource, overlayState = overlayState)
        advanceUntilIdle()

        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onDropPin(startCoord, legEnds = null)
        advanceUntilIdle()
        assertThat(vm.uiState.value.placeCard?.isDroppedPin).isTrue()
        assertThat(vm.uiState.value.placeCard?.address).isEqualTo("Thumsee 1, 83435 Bad Reichenhall")

        vm.onAction(TrailMakerAction.ClosePlaceCard)
        assertThat(vm.uiState.value.placeCard).isNull()
        assertThat(overlayState.overlay.value?.droppedPin).isNotNull()

        handler.onTapDroppedPin()
        assertThat(vm.uiState.value.placeCard?.isDroppedPin).isTrue()
        vm.onAction(TrailMakerAction.RemoveDroppedPin)
        assertThat(overlayState.overlay.value?.droppedPin).isNull()

        handler.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        handler.onDropPin(midCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        assertThat(handler.onBeginPinDrag(1)).isTrue()
        handler.onMovePinDrag(endCoord)
        handler.onEndPinDrag()
        advanceUntilIdle()

        assertThat(overlayState.overlay.value?.pins?.get(1)?.coordinate).isEqualTo(endCoord)
    }

    @Test
    fun saveSuccessClearsDraftAndEmitsHikeIdWhileFailureKeepsDraftIntact() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val hikeRepo = FakeHikeRepository()
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(
            draftRepository = draftRepo,
            hikeRepository = hikeRepo,
            overlayState = overlayState
        )
        advanceUntilIdle()

        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        handler.onDropPin(endCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        hikeRepo.nextDrawnTrailSaveFailure = IOException("Disk full")
        vm.onAction(TrailMakerAction.OpenSaveDialog)
        vm.onAction(TrailMakerAction.UpdateNameDraft("Saturday Ridge"))
        var savedId: HikeId? = null
        vm.onConfirmSave { savedId = it }
        advanceUntilIdle()

        assertThat(savedId).isNull()
        assertThat(vm.uiState.value.refusal).isEqualTo(TrailDraftRefusal.NOT_SAVED)
        assertThat(draftRepo.currentStoredDraft.isEmpty).isFalse()

        hikeRepo.nextDrawnTrailSaveFailure = null
        vm.onAction(TrailMakerAction.DismissRefusal)
        vm.onAction(TrailMakerAction.OpenSaveDialog)
        vm.onAction(TrailMakerAction.UpdateNameDraft("Saturday Ridge"))
        vm.onConfirmSave { savedId = it }
        advanceUntilIdle()

        val id = requireNotNull(savedId)
        assertThat(draftRepo.currentStoredDraft.isEmpty).isTrue()
        val savedHike = requireNotNull(hikeRepo.observeHike(id).first())
        assertThat(savedHike.title).isEqualTo("Saturday Ridge")
        assertThat(savedHike.durationSeconds).isNull()
    }

    @Test
    fun closeEmptyClosesImmediatelyWhileNonEmptyShowsDialogAndDiscardClearsDraft() = runTest(testDispatcher) {
        val draftRepo = FakeTrailDraftRepository()
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(draftRepository = draftRepo, overlayState = overlayState)
        advanceUntilIdle()

        var closedCount = 0
        vm.onCloseRequested { closedCount += 1 }
        advanceUntilIdle()
        assertThat(closedCount).isEqualTo(1)
        assertThat(vm.uiState.value.showCloseDialog).isFalse()

        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        vm.onCloseRequested { closedCount += 1 }
        assertThat(vm.uiState.value.showCloseDialog).isTrue()
        assertThat(closedCount).isEqualTo(1)

        vm.onDiscardTrail { closedCount += 1 }
        advanceUntilIdle()
        assertThat(closedCount).isEqualTo(2)
        assertThat(draftRepo.currentStoredDraft.isEmpty).isTrue()
    }

    @Test
    fun shadesHikingDraftFromCachedGraphOnlyHidesDuringDragAndHonorsSharedColoring() = runTest(testDispatcher) {
        val cachedGraph = mountainHikingGraph()
        val graphProvider = FakeTrailGraphProvider(graph = cachedGraph, cachedGraph = cachedGraph)
        val settingsRepo = FakeUserSettingsRepository()
        val overlayState = TrailDraftOverlayState()
        val router = FakeTrailLegRouter { ends, _ ->
            TrailLegRoute(listOf(ends.start, ends.end), distanceMeters = 1_200.0, snap = TrailLegSnap.Snapped)
        }
        val vm = createViewModel(
            userSettingsRepository = settingsRepo,
            router = router,
            trailGraphProvider = graphProvider,
            overlayState = overlayState
        )
        advanceUntilIdle()

        val handler = requireNotNull(overlayState.interactionHandler)
        handler.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        handler.onDropPin(endCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()

        assertThat(graphProvider.assembledGraphCalls).isEqualTo(0)
        assertThat(graphProvider.cachedGraphOnlyCalls).isAtLeast(1)
        assertThat(vm.uiState.value.showsColoringSection).isTrue()
        assertThat(overlayState.overlay.value?.shadedStretches?.map { it.shade }).containsExactly(RouteShade.EASY)

        assertThat(handler.onBeginPinDrag(0)).isTrue()
        assertThat(overlayState.overlay.value?.shadedStretches).isEmpty()
        handler.onCancelPinDrag()
        assertThat(overlayState.overlay.value?.shadedStretches).hasSize(1)

        vm.onAction(TrailMakerAction.SelectRouteColoring(RouteColoring.OFF))
        advanceUntilIdle()
        assertThat(settingsRepo.userSettings.first().routeColoring).isEqualTo(RouteColoring.OFF)
        assertThat(overlayState.overlay.value?.shadedStretches).isEmpty()
        assertThat(vm.uiState.value.showsColoringSection).isTrue()

        vm.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.WALKING))
        advanceUntilIdle()
        assertThat(vm.uiState.value.showsColoringSection).isFalse()

        vm.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.HIKING))
        vm.onAction(TrailMakerAction.SelectRouteColoring(RouteColoring.DIFFICULTY))
        advanceUntilIdle()
        assertThat(vm.uiState.value.showsColoringSection).isTrue()
        assertThat(overlayState.overlay.value?.shadedStretches).hasSize(1)

        vm.onDiscardTrail {}
        advanceUntilIdle()
        assertThat(vm.uiState.value.showsColoringSection).isFalse()
    }

    @Test
    fun planATrailHerePreservesSavedDraftStopsAndSettings() = runTest(testDispatcher) {
        val wp1 = TrailWaypoint.at(startCoord, name = "Thumsee", id = "a")
        val wp2 = TrailWaypoint.at(midCoord, name = "Kaitl", id = "b")
        val draftRepo = FakeTrailDraftRepository(
            initialDraft = StoredTrailDraft(
                waypoints = listOf(wp1, wp2),
                travelMode = TrailTravelMode.WALKING,
                snapsToPaths = false
            )
        )
        val overlayState = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Overlook")
        }
        val vm = createViewModel(draftRepository = draftRepo, overlayState = overlayState)
        advanceUntilIdle()

        val saved = (draftRepo.loadDraft() as TrailDraftLoadResult.Loaded).draft
        assertThat(saved.waypoints.map { it.name }).containsExactly("Thumsee", "Kaitl", "Overlook").inOrder()
        assertThat(saved.travelMode).isEqualTo(TrailTravelMode.WALKING)
        assertThat(saved.snapsToPaths).isFalse()
        assertThat(vm.uiState.value.rows.map { it.name }).containsExactly("Thumsee", "Kaitl", "Overlook").inOrder()
    }

    @Test
    fun planATrailHereFillsOpenEndOrStartsOpenOnEmptyDraft() = runTest(testDispatcher) {
        val startOnlyRepo = FakeTrailDraftRepository(
            initialDraft = StoredTrailDraft(
                waypoints = listOf(TrailWaypoint.at(startCoord, name = "Thumsee", id = "a")),
                startIsOpen = false
            )
        )
        val startOnlyOverlay = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Summit")
        }
        createViewModel(draftRepository = startOnlyRepo, overlayState = startOnlyOverlay)
        advanceUntilIdle()
        val filled = (startOnlyRepo.loadDraft() as TrailDraftLoadResult.Loaded).draft
        assertThat(filled.waypoints.map { it.name }).containsExactly("Thumsee", "Summit").inOrder()
        assertThat(filled.startIsOpen).isFalse()

        val emptyRepo = FakeTrailDraftRepository()
        val emptyOverlay = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Summit")
        }
        createViewModel(draftRepository = emptyRepo, overlayState = emptyOverlay)
        advanceUntilIdle()
        val fromEmpty = (emptyRepo.loadDraft() as TrailDraftLoadResult.Loaded).draft
        assertThat(fromEmpty.waypoints.map { it.name }).containsExactly("Summit")
        assertThat(fromEmpty.startIsOpen).isTrue()
    }

    @Test
    fun readFailureProtectsExistingDraftAndRetryAppendsPendingDestinationOnce() = runTest(testDispatcher) {
        val drawingA = StoredTrailDraft(
            waypoints = listOf(
                TrailWaypoint.at(startCoord, name = "Thumsee", id = "a"),
                TrailWaypoint.at(midCoord, name = "Kaitl", id = "b")
            ),
            travelMode = TrailTravelMode.WALKING,
            snapsToPaths = false
        )
        val backing = FakeTrailDraftRepository(initialDraft = drawingA)
        var failNextRead = true
        val flakyRepo = object : TrailDraftRepository by backing {
            override suspend fun loadDraft(): TrailDraftLoadResult {
                if (failNextRead) {
                    failNextRead = false
                    return TrailDraftLoadResult.ReadFailed(IOException("transient read error"))
                }
                return backing.loadDraft()
            }
        }
        val overlayState = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Overlook")
        }
        val vm = createViewModel(draftRepository = flakyRepo, overlayState = overlayState)
        advanceUntilIdle()

        // Failed read freezes editing, leaves drawing A untouched, and does not consume destination.
        assertThat(vm.uiState.value.restoreFailure).isEqualTo(TrailDraftRestoreFailure.READ_FAILED)
        assertThat(vm.uiState.value.isEditingEnabled).isFalse()
        assertThat(backing.saveCount).isEqualTo(0)
        assertThat(backing.currentStoredDraft).isEqualTo(drawingA)

        // Edits, drops, and close attempts while frozen do not overwrite A.
        overlayState.interactionHandler?.onDropPin(endCoord, legEnds = null)
        vm.onAction(TrailMakerAction.SelectTravelMode(TrailTravelMode.HIKING))
        var closedCount = 0
        vm.onCloseRequested { closedCount += 1 }
        vm.onDiscardTrail { closedCount += 1 }
        advanceUntilIdle()
        assertThat(closedCount).isEqualTo(0)
        assertThat(backing.saveCount).isEqualTo(0)
        assertThat(backing.currentStoredDraft).isEqualTo(drawingA)

        // Retrying succeeds, restores A, and appends the pending destination exactly once.
        vm.onAction(TrailMakerAction.RetryRestore)
        advanceUntilIdle()
        assertThat(vm.uiState.value.restoreFailure).isNull()
        assertThat(vm.uiState.value.isEditingEnabled).isTrue()
        assertThat(vm.uiState.value.rows.map { it.name }).containsExactly("Thumsee", "Kaitl", "Overlook").inOrder()
        assertThat(backing.currentStoredDraft.waypoints.map { it.name })
            .containsExactly("Thumsee", "Kaitl", "Overlook")
            .inOrder()
        assertThat(backing.saveCount).isEqualTo(1)
    }

    @Test
    fun malformedDraftIsPreservedUntilExplicitStartFreshDecision() = runTest(testDispatcher) {
        var rawMalformedBytes: String? = "{corrupt"
        var clearCount = 0
        var saveCount = 0
        val backing = FakeTrailDraftRepository()
        val malformedRepo = object : TrailDraftRepository by backing {
            override suspend fun loadDraft(): TrailDraftLoadResult = if (rawMalformedBytes != null) {
                TrailDraftLoadResult.Malformed(IllegalArgumentException("bad json"))
            } else {
                backing.loadDraft()
            }

            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
                saveCount += 1
                return backing.saveDraft(draft)
            }

            override suspend fun clearDraft(): Result<Unit> {
                clearCount += 1
                rawMalformedBytes = null
                return backing.clearDraft()
            }
        }
        val overlayState = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Summit")
        }
        val vm = createViewModel(draftRepository = malformedRepo, overlayState = overlayState)
        advanceUntilIdle()

        assertThat(vm.uiState.value.restoreFailure).isEqualTo(TrailDraftRestoreFailure.MALFORMED)
        assertThat(vm.uiState.value.isEditingEnabled).isFalse()
        assertThat(rawMalformedBytes).isEqualTo("{corrupt")
        assertThat(saveCount).isEqualTo(0)
        assertThat(clearCount).isEqualTo(0)

        // Attempted edits and closes leave malformed bytes untouched.
        overlayState.interactionHandler?.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.Open(TrailStopRole.Start)))
        vm.onDiscardTrail {}
        advanceUntilIdle()
        assertThat(rawMalformedBytes).isEqualTo("{corrupt")
        assertThat(saveCount).isEqualTo(0)
        assertThat(clearCount).isEqualTo(0)

        // Explicit Start Fresh clears the malformed row and applies the pending destination once.
        vm.onAction(TrailMakerAction.StartFreshAfterRestoreFailure)
        advanceUntilIdle()
        assertThat(clearCount).isEqualTo(1)
        assertThat(rawMalformedBytes).isNull()
        assertThat(vm.uiState.value.restoreFailure).isNull()
        assertThat(vm.uiState.value.isEditingEnabled).isTrue()
        assertThat(backing.currentStoredDraft.waypoints.map { it.name }).containsExactly("Summit")
    }

    @Test
    fun temporaryLaunchRefusesKeepForLaterAndLeavesStorageUntouched() = runTest(testDispatcher) {
        var daoWrites = 0
        var daoClears = 0
        val temporaryRepo = object : TrailDraftRepository by FakeTrailDraftRepository() {
            override suspend fun loadDraft(): TrailDraftLoadResult = TrailDraftLoadResult.TemporaryStorage

            override suspend fun saveDraft(draft: StoredTrailDraft): Result<Unit> {
                daoWrites += 1
                return Result.failure(LibraryUnavailableException())
            }

            override suspend fun clearDraft(): Result<Unit> {
                daoClears += 1
                return Result.failure(LibraryUnavailableException())
            }
        }
        val overlayState = TrailDraftOverlayState().apply {
            requestPlanDestination(coordinate = endCoord, name = "Summit")
        }
        val vm = createViewModel(draftRepository = temporaryRepo, overlayState = overlayState)
        advanceUntilIdle()

        assertThat(vm.uiState.value.isTemporaryStorage).isTrue()
        assertThat(vm.uiState.value.restoreFailure).isNull()
        assertThat(vm.uiState.value.isEditingEnabled).isTrue()
        assertThat(daoWrites).isEqualTo(0)

        overlayState.interactionHandler?.onDropPin(startCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(daoWrites).isEqualTo(0)

        // Keep for Later never closes as if stored and never touches the DAO.
        var closedCount = 0
        vm.onKeepForLater { closedCount += 1 }
        advanceUntilIdle()
        assertThat(closedCount).isEqualTo(0)
        assertThat(vm.uiState.value.closeFailure).isEqualTo(TrailDraftCloseFailure.KEEP_FOR_LATER_TEMPORARY)
        assertThat(daoWrites).isEqualTo(0)

        // Discard leaves cleanly without calling clearDraft() on the DAO.
        vm.onDiscardTrail { closedCount += 1 }
        advanceUntilIdle()
        assertThat(closedCount).isEqualTo(1)
        assertThat(daoClears).isEqualTo(0)
    }

    @Test
    fun makerTipsWaitForSaveableRouteAndAlternativesThenRetireOnUse() = runTest(testDispatcher) {
        val tipsRepo = FakeFirstRunTipsRepository(initialEnabled = true)
        val altPath = TrailLegPath(
            listOf(startCoord, GeoCoordinate(47.7290, 12.8190), endCoord),
            distanceMeters = 1_650.0
        )
        var provideAlternatives = false
        val router = FakeTrailLegRouter(
            handler = { _, _ ->
                TrailLegRoute(
                    coordinates = listOf(startCoord, midCoord, endCoord),
                    distanceMeters = 1_300.0,
                    snap = TrailLegSnap.Snapped,
                    alternatives = if (provideAlternatives) listOf(altPath) else emptyList()
                )
            }
        )
        val overlayState = TrailDraftOverlayState()
        val vm = createViewModel(
            firstRunTipsRepository = tipsRepo,
            router = router,
            overlayState = overlayState
        )
        advanceUntilIdle()
        // Empty draft cannot be saved yet, so no maker tip shows.
        assertThat(vm.uiState.value.activeTip).isNull()

        // Fill start and destination -> MAKER_MAP_STOPS appears.
        pickSearchStop(vm, TrailStopSearchTarget.Open(TrailStopRole.Start), "s1", "Start", startCoord)
        pickSearchStop(vm, TrailStopSearchTarget.Open(TrailStopRole.End), "s2", "End", endCoord)
        advanceUntilIdle()
        assertThat(vm.uiState.value.activeTip).isEqualTo(FirstRunTip.MAKER_MAP_STOPS)

        // Drop a pin and add it as a stop -> retires MAKER_MAP_STOPS. Without alternatives, second tip stays hidden.
        overlayState.interactionHandler?.onDropPin(midCoord, legEnds = null)
        vm.onAction(TrailMakerAction.AddStopFromPlaceCard)
        advanceUntilIdle()
        assertThat(tipsRepo.usedTips).contains(FirstRunTip.MAKER_MAP_STOPS)
        assertThat(vm.uiState.value.activeTip).isNull()

        // Once a leg offers a gray alternative route -> MAKER_ROUTE_CHOICE appears, then retires when chosen.
        provideAlternatives = true
        pickSearchStop(vm, TrailStopSearchTarget.NewStop, "s3", "Ridge", GeoCoordinate(47.7310, 12.8350))
        advanceUntilIdle()
        assertThat(vm.uiState.value.activeTip).isEqualTo(FirstRunTip.MAKER_ROUTE_CHOICE)

        overlayState.interactionHandler?.onChooseAlternative(legIndex = 2, alternativeIndex = 0)
        advanceUntilIdle()
        assertThat(tipsRepo.usedTips).contains(FirstRunTip.MAKER_ROUTE_CHOICE)
        assertThat(vm.uiState.value.activeTip).isNull()
    }

    private fun pickSearchStop(
        vm: TrailMakerViewModel,
        target: TrailStopSearchTarget,
        id: String,
        name: String,
        coordinate: GeoCoordinate
    ) {
        vm.onAction(TrailMakerAction.OpenStopSearch(target))
        vm.onAction(
            TrailMakerAction.PickSearchResult(
                TrailStopSearchResult(id = id, name = name, subtitle = "", coordinate = coordinate)
            )
        )
    }

    private fun mountainHikingGraph(): TrailGraph = TrailGraph(
        nodes = listOf(
            TrailGraphNode(1L, startCoord.latitude, startCoord.longitude),
            TrailGraphNode(2L, endCoord.latitude, endCoord.longitude)
        ),
        edges = listOf(
            TrailGraphEdge(
                id = TrailGraphEdgeId(77L, 0),
                fromNodeId = 1L,
                toNodeId = 2L,
                lengthMeters = 1_200.0,
                highway = "path",
                sacScale = "mountain_hiking"
            )
        )
    )
}
