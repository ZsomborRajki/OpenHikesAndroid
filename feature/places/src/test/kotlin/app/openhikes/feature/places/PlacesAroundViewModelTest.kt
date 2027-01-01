package app.openhikes.feature.places

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceReach
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WikidataFetchResult
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.navigation.PlacesAroundRoute
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlacesAroundViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun liveAreaRefreshesTheSelectedElementAndItsProjectionUnderTheOriginalId() = runTest {
        val fresh = FakeTrailPointSource.SEEDED_THUMSEE_PLACES.last()
        val old = fresh.copy(
            id = "cached",
            name = "Valley Summit",
            coordinate = THUMSEE_LOOP.first().coordinate,
            osm = fresh.osm?.copy(wikidata = null)
        )
        val source = FakeTrailPointSource(listOf(fresh), listOf(old), nextOutage = PlaceSearchOutage.OFFLINE)
        val camera = MapCameraTracker().apply { update(MapCameraState(center = old.coordinate, zoom = 14.0)) }
        val viewModel = createViewModel(source, cameraTracker = camera)
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().listing.onTrail.single().row.place).isEqualTo(old)
            viewModel.onSelectPlace(old.id)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isNull()
            source.nextOutage = null
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val refreshed = expectMostRecentItem()
            assertThat(refreshed.outage).isNull()
            assertThat(refreshed.listing.onTrail).isEmpty()
            val row = refreshed.listing.nearby.single().row
            assertThat(row.place).isEqualTo(fresh.copy(id = old.id))
            assertThat(refreshed.selectedCard?.row).isEqualTo(row)
            assertThat(refreshed.selectedCard?.wikidataPlace?.item).isEqualTo(FakeTrailPointSource.SEEDED_WIKIDATA_ITEM)

            // An explicit area match stays visible outside the selected corridor reach.
            viewModel.onSelectReach(TrailPlaceReach.ON_TRAIL)
            source.useStoredSquares = true
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val stored = expectMostRecentItem()
            assertThat(stored.outage).isNull()
            assertThat(stored.selectedCard?.row).isEqualTo(row)

            source.nextOutage = PlaceSearchOutage.OFFLINE
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().listing.nearby.single().row).isEqualTo(row)
            viewModel.onAddPlace(old.id)
            advanceUntilIdle()
            val saved = checkNotNull(expectMostRecentItem().selectedCard)
            assertThat(saved.isOnHike).isTrue()
            assertThat(saved.row.place.name).isEqualTo(fresh.name)
        }
    }

    @Test
    fun restoresTheCardUnderAPhotoOnlyWhileTheHikeStillHasThatPlace() = runTest {
        val place = heldOsmPlace(HikeId("h-thumsee"), id = "peak", name = "Peak", wikidata = "Q101")
        val saved = SavedStateHandle()
        createViewModel(FakeTrailPointSource(), initialPlaces = listOf(place), savedState = saved)
            .onSelectPlace(place.id)
        fun restored() = SavedStateHandle(saved.keys().associateWith { saved.get<String>(it) })

        val reopened = createViewModel(FakeTrailPointSource(), initialPlaces = listOf(place), savedState = restored())
        reopened.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.row?.id).isEqualTo(place.id)
        }
        val removed = createViewModel(FakeTrailPointSource(), savedState = restored())
        removed.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard).isNull()
        }
    }

    @Test
    fun searchesCorridorNarrowsWithoutRequeryAndOpensWikidataCard() = runTest {
        val pointSource = FakeTrailPointSource()
        val overlay = TrailPlacesOverlayState()
        val viewModel = createViewModel(pointSource, overlayState = overlay)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.phase).isEqualTo(PlacesAroundPhase.FOUND)
            assertThat(loaded.listing.onTrail.map { it.row.place.name })
                .containsAtLeast("Thumsee Car Park", "Lakeshore Hut")
            assertThat(loaded.listing.nearby.map { it.row.place.name }).contains("Thumsee Kopf")
            val searchesAfterLoad = pointSource.searchCount
            assertThat(searchesAfterLoad).isGreaterThan(0)

            // Narrowing reach from AROUND (1 km) -> ON_TRAIL filters locally with zero new queries.
            viewModel.onSelectReach(TrailPlaceReach.ON_TRAIL)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().listing.nearby).isEmpty()
            assertThat(pointSource.searchCount).isEqualTo(searchesAfterLoad)

            // Widening back to NEARBY brings Thumsee Kopf back without re-asking.
            viewModel.onSelectReach(TrailPlaceReach.NEARBY)
            advanceUntilIdle()
            val summit = expectMostRecentItem().listing.nearby.first { it.row.place.name == "Thumsee Kopf" }
            assertThat(pointSource.searchCount).isEqualTo(searchesAfterLoad)

            // Selecting Thumsee Kopf opens card with Wikipedia summary + photo.
            val handler = checkNotNull(overlay.claims.value.values.single().handler)
            viewModel.haptics.test {
                handler.onTapCandidatePin(summit.id)
                advanceUntilIdle()
                assertThat(awaitItem()).isEqualTo(InteractionHaptic.TARGET_HIT)
                handler.onTapCandidatePin(summit.id)
                advanceUntilIdle()
                expectNoEvents()
            }
            val withCard = expectMostRecentItem()
            assertThat(withCard.selectedCard?.isOnHike).isFalse()
            assertThat(withCard.selectedCard?.wikidataPlace?.article?.title).isEqualTo("Thumsee Kopf")

            // Adding from card keeps card open and transitions it to the saved hike-scoped row.
            viewModel.haptics.test {
                viewModel.onAddPlace(summit.id)
                advanceUntilIdle()
                assertThat(awaitItem()).isEqualTo(InteractionHaptic.TARGET_HIT)
                viewModel.onAddPlace(summit.id)
                advanceUntilIdle()
                expectNoEvents()
            }
            val afterAdd = expectMostRecentItem()
            assertThat(afterAdd.selectedCard?.isOnHike).isTrue()
            assertThat(afterAdd.selectedCard?.row?.id).isNotEqualTo(summit.id)
            val savedSummit = afterAdd.listing.nearby.first { it.row.place.name == "Thumsee Kopf" }
            assertThat(savedSummit.isAdded).isTrue()
            assertThat(afterAdd.selectedCard?.row?.id).isEqualTo(savedSummit.id)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun settlesToIdleAndKeepsSavedPlacesWhenAllKindsHidden() = runTest {
        val pointSource = FakeTrailPointSource()
        val settingsRepo = FakeUserSettingsRepository()
        TrailPointQuery.searchableSymbols.forEach { symbol ->
            settingsRepo.setPlaceSymbolVisible(symbol, visible = false)
        }
        val savedOwn = TrailPoint(
            id = "own-1",
            hikeId = HikeId("h-thumsee"),
            coordinate = GeoCoordinate(47.7185, 12.8318),
            name = "Boathouse",
            symbol = TrailPlaceSymbol.SHELTER.rawValue
        )
        val viewModel = createViewModel(
            pointSource = pointSource,
            settingsRepository = settingsRepo,
            initialPlaces = listOf(savedOwn)
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val settled = expectMostRecentItem()
            assertThat(settled.needsKind).isTrue()
            assertThat(settled.phase).isEqualTo(PlacesAroundPhase.FOUND)
            assertThat(pointSource.searchCount).isEqualTo(0)
            assertThat(settled.listing.onTrail.map { it.row.place.name }).containsExactly("Boathouse")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun switchingEveryKindOffAfterASearchNeedsAKindUntilOneIsBackOn() = runTest {
        for (outage in listOf(null, PlaceSearchOutage.OFFLINE)) {
            val settings = FakeUserSettingsRepository()
            val source = FakeTrailPointSource(nextOutage = outage)
            val viewModel = createViewModel(source, settingsRepository = settings)
            viewModel.uiState.test {
                advanceUntilIdle()
                val searched = expectMostRecentItem()
                assertThat(searched.phase)
                    .isEqualTo(if (outage == null) PlacesAroundPhase.FOUND else PlacesAroundPhase.FAILED)
                assertThat(searched.needsKind).isFalse()

                TrailPointQuery.searchableSymbols.forEach { settings.setPlaceSymbolVisible(it, visible = false) }
                advanceUntilIdle()
                val allOff = expectMostRecentItem()
                assertThat(allOff.needsKind).isTrue()
                assertThat(allOff.listing.isEmpty).isTrue()

                settings.setPlaceSymbolVisible(TrailPlaceSymbol.SUMMIT, visible = true)
                advanceUntilIdle()
                assertThat(expectMostRecentItem().needsKind).isFalse()
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Test
    fun refreshesSearchThisAreaPillWhenZoomChanges() = runTest {
        val thumsee = GeoCoordinate(47.72, 12.83)
        val cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = thumsee, zoom = 10.0)) }
        val overlayState = TrailPlacesOverlayState()
        val viewModel = createViewModel(
            pointSource = FakeTrailPointSource(),
            cameraTracker = cameraTracker,
            overlayState = overlayState
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            expectMostRecentItem()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isFalse()

            cameraTracker.update(MapCameraState(center = thumsee, zoom = 16.0))
            advanceUntilIdle()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isTrue()

            cameraTracker.update(MapCameraState(center = thumsee, zoom = 8.0))
            advanceUntilIdle()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun filtersCandidateSymbolsWhileKeepingAddedHikePlaces() = runTest {
        val viewModel = createViewModel(FakeTrailPointSource())

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            val summit = loaded.listing.nearby.first { it.row.place.name == "Thumsee Kopf" }

            // Hiding SUMMIT removes unheld candidate Thumsee Kopf.
            viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().listing.nearby.map { it.row.place.name })
                .doesNotContain("Thumsee Kopf")

            // Re-enabling SUMMIT restores it; once added to the hike, hiding SUMMIT keeps held places.
            viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = true)
            advanceUntilIdle()
            expectMostRecentItem()
            viewModel.onAddPlace(summit.id)
            advanceUntilIdle()
            expectMostRecentItem()

            viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().listing.nearby.map { it.row.place.name }).contains("Thumsee Kopf")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun retrySearchesTheFailedAreaAfterAnotherPanWithOnlyTheKindsStillShown() = runTest {
        val source = FakeTrailPointSource(placesList = emptyList())
        val settings = FakeUserSettingsRepository()
        val camera = MapCameraTracker()
        val viewModel = createViewModel(source, settingsRepository = settings, cameraTracker = camera)
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().phase).isEqualTo(PlacesAroundPhase.FOUND)

            camera.update(MapCameraState(center = GeoCoordinate(47.62, 12.97), zoom = 14.0))
            val area = checkNotNull(camera.currentSearchableArea())
            source.nextOutage = PlaceSearchOutage.OFFLINE
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().phase).isEqualTo(PlacesAroundPhase.FAILED)
            assertThat(source.lastRequestedArea).isEqualTo(area)
            val requests = source.searchCount

            camera.update(MapCameraState(center = GeoCoordinate(47.81, 12.77), zoom = 15.0))
            settings.setPlaceSymbolVisible(TrailPlaceSymbol.PARKING, visible = false)
            advanceUntilIdle()
            source.nextOutage = null
            viewModel.onRetrySearch()
            advanceUntilIdle()
            assertThat(source.searchCount).isEqualTo(requests + 1)
            assertThat(source.lastRequestedArea).isEqualTo(area)
            assertThat(source.lastRequestedSymbols)
                .containsExactlyElementsIn(TrailPointQuery.searchableSymbols - TrailPlaceSymbol.PARKING)
            val recovered = expectMostRecentItem()
            assertThat(recovered.phase).isEqualTo(PlacesAroundPhase.FOUND)
            assertThat(recovered.outage).isNull()
        }
    }

    @Test
    fun retryAfterInitialFailureSearchesTheTrailEvenWithAnotherAreaVisible() = runTest {
        val source = FakeTrailPointSource(nextOutage = PlaceSearchOutage.OFFLINE)
        val camera = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.62, 12.97), zoom = 14.0))
        }
        val viewModel = createViewModel(source, cameraTracker = camera)
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().phase).isEqualTo(PlacesAroundPhase.FAILED)
            val corridor = checkNotNull(source.lastRequestedArea)
            assertThat(corridor).isNotEqualTo(camera.currentSearchableArea())

            source.nextOutage = null
            viewModel.onRetrySearch()
            advanceUntilIdle()
            assertThat(source.lastRequestedArea).isEqualTo(corridor)
            val recovered = expectMostRecentItem()
            assertThat(recovered.phase).isEqualTo(PlacesAroundPhase.FOUND)
            assertThat(listedNames(recovered)).contains("Thumsee Car Park")
        }
    }

    @Test
    fun refusedStretchesAndAreaSearchStandInWithTheShownKindsAndTheListAndMapAgree() = runTest {
        val valley = GeoCoordinate(47.62, 12.97)
        val places = FakeTrailPointSource.crowdedValley(center = valley, summitNorthMeters = 800.0)
        val summit = places.last()
        val pointSource = FakeTrailPointSource(
            placesList = emptyList(),
            cachedList = places,
            nextOutage = PlaceSearchOutage.OFFLINE
        )
        val settings = FakeUserSettingsRepository()
        TrailPointQuery.searchableSymbols.filter { it != TrailPlaceSymbol.SUMMIT }.forEach { symbol ->
            settings.setPlaceSymbolVisible(symbol, visible = false)
        }
        val overlayState = TrailPlacesOverlayState()
        val viewModel = createViewModel(
            pointSource = pointSource,
            settingsRepository = settings,
            cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = valley, zoom = 14.0)) },
            overlayState = overlayState,
            route = listOf(
                RouteCoordinate(valley.latitude, valley.longitude),
                RouteCoordinate(summit.coordinate.latitude, summit.coordinate.longitude)
            )
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val corridor = expectMostRecentItem()
            assertThat(pointSource.lastCachedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(corridor.phase).isEqualTo(PlacesAroundPhase.FOUND)
            assertThat(corridor.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(listedNames(corridor)).containsExactly(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(listedIds(corridor))

            // The area holds the same summit, so the answer leaves the state as it was.
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val area = viewModel.uiState.value
            assertThat(pointSource.lastCachedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(listedNames(area)).containsExactly(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(area.outage).isEqualTo(PlaceSearchOutage.OFFLINE)

            // Switching car parks on asks the trail's stretches and the searched area again.
            val readsBefore = pointSource.cachedReadCount
            settings.setPlaceSymbolVisible(TrailPlaceSymbol.PARKING, visible = true)
            advanceUntilIdle()
            val widened = expectMostRecentItem()
            assertThat(pointSource.cachedReadCount).isGreaterThan(readsBefore + 1)
            assertThat(pointSource.lastCachedSymbols)
                .containsExactly(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.PARKING)
            assertThat(listedNames(widened)).contains(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(listedNames(widened).size).isGreaterThan(1)
            assertThat(widened.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(listedIds(widened))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun longPressWhileSettingsAreStillReadingIsKeptAndPinsFollowOnceRead() = runTest {
        val heldSettings = MutableSharedFlow<UserSettings>(replay = 1)
        val overlayState = TrailPlacesOverlayState()
        val savedOwn = TrailPoint(
            id = "own-1",
            hikeId = HikeId("h-thumsee"),
            coordinate = GeoCoordinate(47.7185, 12.8318),
            name = "Boathouse"
        )
        val viewModel = createViewModel(
            pointSource = FakeTrailPointSource(),
            settingsRepository = FakeUserSettingsRepository(settingsFlowOverride = heldSettings),
            overlayState = overlayState,
            initialPlaces = listOf(savedOwn)
        )
        val routeKey = PlacesAroundRoute(HikeId("h-thumsee"))

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // The settings have not been read yet, but the map already takes a long press here.
            val early = checkNotNull(overlayState.claimFor(routeKey))
            assertThat(early.overlay.allowLongPressDrop).isTrue()
            assertThat(early.overlay.pins).isEmpty()
            assertThat(early.searchAreaPill?.isVisible).isFalse()
            val dropped = GeoCoordinate(47.7200, 12.8330)
            checkNotNull(early.handler).onLongPressMap(dropped)

            heldSettings.emit(UserSettings())
            advanceUntilIdle()

            assertThat(expectMostRecentItem().pendingLongPressCoordinate).isEqualTo(dropped)
            val loaded = checkNotNull(overlayState.claimFor(routeKey))
            assertThat(loaded.overlay.pins.map { it.id }).containsExactly("own-1")
            assertThat(loaded.handler).isSameInstanceAs(early.handler)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun failedPlaceFilterSaveKeepsLastSavedFilterSkipsWidenedSearchAndRecoversOnRetry() = runTest {
        val pointSource = FakeTrailPointSource()
        val settingsRepo = FakeUserSettingsRepository(
            initialSettings = UserSettings(hiddenPlaceSymbols = setOf(TrailPlaceSymbol.SUMMIT))
        )
        val overlayState = TrailPlacesOverlayState()
        val viewModel = createViewModel(
            pointSource = pointSource,
            settingsRepository = settingsRepo,
            overlayState = overlayState
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            val searchesBefore = pointSource.searchCount
            val listedBefore = listedIds(loaded)
            val pinsBefore = candidatePinIds(overlayState)
            assertThat(loaded.shownSymbols).doesNotContain(TrailPlaceSymbol.SUMMIT)

            // Failing toggle to turn SUMMIT on keeps saved listing/pins and does not widen corridor search.
            settingsRepo.nextWriteFailure = IOException("disk full")
            viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = true)
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.failedFilterSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(failed.shownSymbols).doesNotContain(TrailPlaceSymbol.SUMMIT)
            assertThat(listedIds(failed)).isEqualTo(listedBefore)
            assertThat(candidatePinIds(overlayState)).isEqualTo(pinsBefore)
            assertThat(pointSource.searchCount).isEqualTo(searchesBefore)

            // Retry persists SUMMIT, clears the error, and triggers the widened search.
            viewModel.onRetryFilterSave()
            advanceUntilIdle()

            val retried = expectMostRecentItem()
            assertThat(retried.failedFilterSymbols).isEmpty()
            assertThat(retried.shownSymbols).contains(TrailPlaceSymbol.SUMMIT)
            assertThat(settingsRepo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.SUMMIT)
            assertThat(pointSource.searchCount).isGreaterThan(searchesBefore)

            // Dismiss clears a failure while leaving saved settings intact.
            settingsRepo.nextWriteFailure = IOException("disk full")
            viewModel.onToggleSymbol(TrailPlaceSymbol.SHELTER, visible = false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedFilterSymbols).containsExactly(TrailPlaceSymbol.SHELTER)

            viewModel.onDismissFilterSaveError()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedFilterSymbols).isEmpty()
            assertThat(settingsRepo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.SHELTER)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun keepsSelectedPlaceArticleAndPhotoWhenEarlierLookupResolvesOrFailsLate() = runTest {
        val hikeId = HikeId("h-thumsee")
        val p1 = heldOsmPlace(hikeId, id = "p-1", name = "First Peak", wikidata = "Q101")
        val p2 = heldOsmPlace(hikeId, id = "p-2", name = "Second Peak", wikidata = "Q202")
        val source = DeferredWikidataPlaceSource()
        val viewModel = createViewModel(
            pointSource = FakeTrailPointSource(placesList = emptyList()),
            wikidataPlaceLookup = WikidataPlaceLookup(source),
            initialPlaces = listOf(p1, p2)
        )
        val q1Place = completeWikidataPlace("Q101", "First Peak", "Alice")
        val q2Place = completeWikidataPlace("Q202", "Second Peak", "Bob")

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // Reverse-order completion: Q1 finishes after Q2, even if Q1 ignores cancellation.
            val q1Reply = source.enqueue("Q101", ignoreCancellation = true)
            val q2Reply = source.enqueue("Q202")
            viewModel.onSelectPlace(p1.id)
            runCurrent()
            viewModel.onSelectPlace(p2.id)
            q2Reply.complete(WikidataFetchResult.Found(q2Place))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(q2Place)

            q1Reply.complete(WikidataFetchResult.Found(q1Place))
            advanceUntilIdle()
            val afterLateQ1 = viewModel.uiState.value.selectedCard
            assertThat(afterLateQ1?.row?.id).isEqualTo(p2.id)
            assertThat(afterLateQ1?.wikidataPlace).isEqualTo(q2Place)
            assertThat(afterLateQ1?.wikidataPlace?.photo?.credit?.author).isEqualTo("Bob")
            assertThat(afterLateQ1?.wikidataPlace?.photo?.credit?.license?.name).isEqualTo("CC BY-SA 4.0")

            // Late failure from an earlier selection also leaves the active card populated.
            val p3 = heldOsmPlace(hikeId, id = "p-3", name = "Third Peak", wikidata = "Q303")
            val q3Fail = source.enqueue("Q303", ignoreCancellation = true)
            val failureViewModel = createViewModel(
                pointSource = FakeTrailPointSource(placesList = emptyList()),
                wikidataPlaceLookup = WikidataPlaceLookup(source),
                initialPlaces = listOf(p3, p2)
            )
            failureViewModel.uiState.test {
                awaitItem()
                advanceUntilIdle()
                val q2Fresh = source.enqueue("Q202")
                failureViewModel.onSelectPlace(p3.id)
                runCurrent()
                failureViewModel.onSelectPlace(p2.id)
                q2Fresh.complete(WikidataFetchResult.Found(q2Place))
                advanceUntilIdle()
                assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(q2Place)

                q3Fail.complete(WikidataFetchResult.Failed("timeout"))
                advanceUntilIdle()
                assertThat(failureViewModel.uiState.value.selectedCard?.row?.id).isEqualTo(p2.id)
                assertThat(failureViewModel.uiState.value.selectedCard?.wikidataPlace).isEqualTo(q2Place)
                cancelAndIgnoreRemainingEvents()
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun closingCardInvalidatesPendingLookupAndReopeningShowsCacheAndRetriesIncomplete() = runTest {
        val hikeId = HikeId("h-thumsee")
        val p1 = heldOsmPlace(hikeId, id = "p-1", name = "First Peak", wikidata = "Q101")
        val source = DeferredWikidataPlaceSource()
        val viewModel = createViewModel(
            pointSource = FakeTrailPointSource(placesList = emptyList()),
            wikidataPlaceLookup = WikidataPlaceLookup(source),
            initialPlaces = listOf(p1)
        )
        val partialQ1 = incompleteWikidataPlace("Q101", "First Peak")
        val completeQ1 = completeWikidataPlace("Q101", "First Peak", "Alice")

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // Closing the card cancels the in-flight lookup before its reply arrives.
            val abandoned = source.enqueue("Q101")
            viewModel.onSelectPlace(p1.id)
            runCurrent()
            viewModel.onCloseCard()
            runCurrent()
            assertThat(source.cancellationsFor("Q101")).isEqualTo(1)
            abandoned.complete(WikidataFetchResult.Failed("cancelled"))
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.selectedCard).isNull()

            // A closed request that ignores cancellation and finishes after the reopened one neither
            // clears the open card nor leaves a stale answer that stops the next reopen from retrying.
            val stale = source.enqueue("Q101", ignoreCancellation = true)
            val partialReply = source.enqueue("Q101")
            viewModel.onSelectPlace(p1.id)
            runCurrent()
            viewModel.onCloseCard()
            viewModel.onSelectPlace(p1.id)
            partialReply.complete(WikidataFetchResult.Found(partialQ1))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(partialQ1)
            stale.complete(WikidataFetchResult.Found(null))
            advanceUntilIdle()
            assertThat(viewModel.uiState.value.selectedCard?.wikidataPlace).isEqualTo(partialQ1)

            viewModel.onCloseCard()
            advanceUntilIdle()
            val retryReply = source.enqueue("Q101")
            viewModel.onSelectPlace(p1.id)
            runCurrent()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(partialQ1)

            retryReply.complete(WikidataFetchResult.Found(completeQ1))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(completeQ1)

            // Reopening a complete cached place displays immediately with no extra source call.
            val callsBeforeCachedReopen = source.callsFor("Q101")
            viewModel.onCloseCard()
            advanceUntilIdle()
            viewModel.onSelectPlace(p1.id)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.wikidataPlace).isEqualTo(completeQ1)
            assertThat(source.callsFor("Q101")).isEqualTo(callsBeforeCachedReopen)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun switchingToPlaceWithoutWikidataInvalidatesPendingLookup() = runTest {
        val hikeId = HikeId("h-thumsee")
        val p2 = heldOsmPlace(hikeId, id = "p-2", name = "Second Peak", wikidata = "Q202")
        val plain = TrailPoint(
            id = "p-plain",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.7185, 12.8318),
            name = "Trailhead"
        )
        val source = DeferredWikidataPlaceSource()
        val viewModel = createViewModel(
            pointSource = FakeTrailPointSource(placesList = emptyList()),
            wikidataPlaceLookup = WikidataPlaceLookup(source),
            initialPlaces = listOf(p2, plain)
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            val lateQ2 = source.enqueue("Q202")
            viewModel.onSelectPlace(p2.id)
            runCurrent()
            viewModel.onSelectPlace(plain.id)
            runCurrent()
            assertThat(source.cancellationsFor("Q202")).isEqualTo(1)
            lateQ2.complete(WikidataFetchResult.Found(completeWikidataPlace("Q202", "Second Peak", "Bob")))
            advanceUntilIdle()

            val plainCard = viewModel.uiState.value.selectedCard
            assertThat(plainCard?.row?.id).isEqualTo(plain.id)
            assertThat(plainCard?.wikidataPlace).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun heldOsmPlace(hikeId: HikeId, id: String, name: String, wikidata: String) = TrailPoint(
        id = id,
        hikeId = hikeId,
        coordinate = GeoCoordinate(47.7185, 12.8318),
        name = name,
        symbol = TrailPlaceSymbol.SUMMIT.rawValue,
        osm = TrailPlaceOsm(elementType = "node", elementId = id.hashCode().toLong(), wikidata = wikidata)
    )

    private fun listedIds(state: PlacesAroundUiState): List<String> =
        (state.listing.onTrail + state.listing.nearby).map { it.id }

    private fun listedNames(state: PlacesAroundUiState): List<String> =
        (state.listing.onTrail + state.listing.nearby).map { it.row.place.name }

    private fun candidatePinIds(overlayState: TrailPlacesOverlayState): List<String> =
        overlayState.claims.value.values.single().overlay.candidates.map { it.id }

    private fun createViewModel(
        pointSource: FakeTrailPointSource,
        settingsRepository: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        wikidataPlaceLookup: WikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
        cameraTracker: MapCameraTracker = MapCameraTracker(),
        overlayState: TrailPlacesOverlayState = TrailPlacesOverlayState(),
        initialPlaces: List<TrailPoint> = emptyList(),
        savedState: SavedStateHandle = SavedStateHandle(),
        route: List<RouteCoordinate> = THUMSEE_LOOP
    ): PlacesAroundViewModel {
        val hike = Hike(
            id = HikeId("h-thumsee"),
            title = "Thumsee Loop",
            distanceMeters = 2_000.0,
            dateEpochMillis = 10_000L,
            route = route,
            places = initialPlaces
        )
        return PlacesAroundViewModel(
            rawHikeId = hike.id.value,
            savedState = savedState,
            hikeRepository = FakeHikeRepository(listOf(hike)),
            userSettingsRepository = settingsRepository,
            trailPointSource = pointSource,
            wikidataPlaceLookup = wikidataPlaceLookup,
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraTracker,
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
    }

    private companion object {
        val THUMSEE_LOOP = listOf(
            RouteCoordinate(47.71842, 12.831774),
            RouteCoordinate(47.719219, 12.830877),
            RouteCoordinate(47.724008, 12.829098),
            RouteCoordinate(47.721500, 12.835700),
            RouteCoordinate(47.71842, 12.831774)
        )
    }
}
