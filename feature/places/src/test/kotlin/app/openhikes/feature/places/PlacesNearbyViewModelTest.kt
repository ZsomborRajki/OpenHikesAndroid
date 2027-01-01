package app.openhikes.feature.places

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapVisibleRegion
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.projectCameraVisibleRegion
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.navigation.PlacesNearbyRoute
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlacesNearbyViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun liveAreaRefreshesTheSelectedIdAndASecondOutageKeepsItsDetailsForAdd() = runTest {
        val old = EDGE_PEAK.copy(coordinate = CORNER_CENTER, name = "Valley Summit")
        val fresh = old.copy(name = "Updated summit", elevationMeters = 920.0)
        val other = EDGE_PEAK.copy(id = "other", coordinate = GeoCoordinate(47.621, 12.97))
        val source = FakeTrailPointSource(listOf(fresh), listOf(old, other), nextOutage = PlaceSearchOutage.OFFLINE)
        val viewModel = nearbyViewModel(
            CORNER_HIKE,
            CORNER_CENTER,
            FakeUserSettingsRepository(),
            source,
            TrailPlacesOverlayState()
        )
        viewModel.uiState.test {
            advanceUntilIdle()
            viewModel.onSelectPlace(old.id)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.row?.place).isEqualTo(old)

            source.nextOutage = null
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val refreshed = expectMostRecentItem()
            assertThat(refreshed.outage).isNull()
            assertThat(refreshed.entries.map { it.entry.row.place }).containsExactly(fresh, other)
            assertThat(refreshed.selectedCard?.row?.place).isEqualTo(fresh)

            source.useStoredSquares = true
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val stored = expectMostRecentItem()
            assertThat(stored.outage).isNull()
            assertThat(stored.selectedCard?.row?.place).isEqualTo(fresh)

            source.nextOutage = PlaceSearchOutage.OFFLINE
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.row?.place).isEqualTo(fresh)
            viewModel.onAddPlace(old.id)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().entries.single { it.entry.isAdded }.entry.row.place.name)
                .isEqualTo(fresh.name)
        }
    }

    @Test
    fun nearbyCardReturnsWithTheHikeButStaysClosedAfterDismissal() = runTest {
        fun nearby(state: SavedStateHandle) = nearbyViewModel(
            CORNER_HIKE,
            CORNER_CENTER,
            FakeUserSettingsRepository(),
            FakeTrailPointSource(),
            TrailPlacesOverlayState(),
            savedState = state,
            places = listOf(EDGE_PEAK)
        )
        val saved = SavedStateHandle()
        nearby(saved).onSelectPlace(EDGE_PEAK.id)
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<String>(it) })
        val reopened = nearby(restored)
        reopened.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.row?.id).isEqualTo(EDGE_PEAK.id)
            reopened.onCloseCard()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard).isNull()
        }
        nearby(restored).uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard).isNull()
        }
    }

    @Test
    fun searchesAroundInitialPositionAndAddsSelectedCandidate() = runTest {
        val hikeId = HikeId("rec-1")
        val here = GeoCoordinate(47.7188, 12.8311)
        val cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 15.0)) }
        val viewModel = PlacesNearbyViewModel(
            savedState = SavedStateHandle(),
            rawHikeId = hikeId.value,
            initialLatitude = here.latitude,
            initialLongitude = here.longitude,
            hikeRepository = FakeHikeRepository(
                listOf(Hike(id = hikeId, title = "Morning Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
            ),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailPointSource = FakeTrailPointSource(),
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraTracker,
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = PhotoCaptureController()
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.entries).isNotEmpty()
            val carPark = loaded.entries.first { it.entry.row.place.name == "Thumsee Car Park" }
            assertThat(carPark.entry.isAdded).isFalse()

            viewModel.onSelectPlace(carPark.id)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.isOnHike).isFalse()

            viewModel.onAddPlace(carPark.id)
            advanceUntilIdle()
            val afterAdd = expectMostRecentItem()
            assertThat(afterAdd.selectedCard?.isOnHike).isTrue()
            val savedEntry = afterAdd.entries.first { it.entry.row.place.name == "Thumsee Car Park" }
            assertThat(savedEntry.entry.isAdded).isTrue()
            assertThat(afterAdd.selectedCard?.row?.id).isEqualTo(savedEntry.id)
            assertThat(savedEntry.id).isNotEqualTo(carPark.id)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun refreshesSearchThisAreaPillAndZoomHintWhenZoomChanges() = runTest {
        val hikeId = HikeId("rec-2")
        val here = GeoCoordinate(47.7188, 12.8311)
        val cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 10.0)) }
        val overlayState = TrailPlacesOverlayState()
        val viewModel = PlacesNearbyViewModel(
            savedState = SavedStateHandle(),
            rawHikeId = hikeId.value,
            initialLatitude = here.latitude,
            initialLongitude = here.longitude,
            hikeRepository = FakeHikeRepository(
                listOf(Hike(id = hikeId, title = "Morning Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
            ),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailPointSource = FakeTrailPointSource(),
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraTracker,
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController()
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val zoomedOut = expectMostRecentItem()
            assertThat(zoomedOut.isZoomedOutTooFar).isTrue()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isFalse()

            cameraTracker.update(MapCameraState(center = here, zoom = 16.0))
            advanceUntilIdle()
            val zoomedIn = expectMostRecentItem()
            assertThat(zoomedIn.isZoomedOutTooFar).isFalse()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isTrue()

            cameraTracker.update(MapCameraState(center = here, zoom = 8.0))
            advanceUntilIdle()
            val zoomedBackOut = expectMostRecentItem()
            assertThat(zoomedBackOut.isZoomedOutTooFar).isTrue()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aRefusedSearchStandsInWithTheShownKindsAndTheListAndMapAgreeAsFiltersWiden() = runTest {
        val here = GeoCoordinate(47.62, 12.97)
        val overlayState = TrailPlacesOverlayState()
        val settings = FakeUserSettingsRepository(
            initialSettings = UserSettings(
                hiddenPlaceSymbols = TrailPointQuery.searchableSymbols.filter { it != TrailPlaceSymbol.SUMMIT }.toSet()
            )
        )
        val pointSource = offlineCrowdedValleySource(here)
        val viewModel = nearbyViewModel(
            hikeId = HikeId("rec-3"),
            here = here,
            settings = settings,
            pointSource = pointSource,
            overlayState = overlayState
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val summitsOnly = expectMostRecentItem()
            assertThat(pointSource.searchCount).isEqualTo(1)
            assertThat(pointSource.cachedReadCount).isEqualTo(1)
            assertThat(pointSource.lastRequestedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(pointSource.lastCachedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(summitsOnly.entries.map { it.entry.row.place.name })
                .containsExactly(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(summitsOnly.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(summitsOnly.entries.map { it.id })

            // Switching car parks on asks again for both kinds; the summit found before stays.
            settings.setPlaceSymbolVisible(TrailPlaceSymbol.PARKING, visible = true)
            advanceUntilIdle()
            val widened = expectMostRecentItem()
            assertThat(pointSource.searchCount).isEqualTo(2)
            assertThat(pointSource.cachedReadCount).isEqualTo(2)
            assertThat(pointSource.lastRequestedSymbols)
                .containsExactly(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.PARKING)
            assertThat(pointSource.lastCachedSymbols)
                .containsExactly(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.PARKING)
            assertThat(widened.entries.map { it.entry.row.place.name })
                .contains(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(widened.entries.size).isGreaterThan(TrailPointQuery.MAXIMUM_STORED_RESULTS)
            assertThat(widened.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(widened.entries.map { it.id })

            // Narrowing back to summits alone filters locally without another lookup.
            settings.setPlaceSymbolVisible(TrailPlaceSymbol.PARKING, visible = false)
            advanceUntilIdle()
            val narrowed = expectMostRecentItem()
            assertThat(pointSource.searchCount).isEqualTo(2)
            assertThat(pointSource.cachedReadCount).isEqualTo(2)
            assertThat(narrowed.entries.map { it.entry.row.place.name })
                .containsExactly(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(narrowed.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(narrowed.entries.map { it.id })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun delayedSettingsWaitForSavedKindsBeforeFirstLookupWhileFramingMapOnceAndKeepingLongPress() = runTest {
        val hikeId = HikeId("rec-delayed")
        val here = GeoCoordinate(47.62, 12.97)
        val heldSettings = MutableSharedFlow<UserSettings>(replay = 1)
        val overlayState = TrailPlacesOverlayState()
        val mapClaimCoordinator = MapClaimCoordinator()
        val pointSource = offlineCrowdedValleySource(here)
        val viewModel = nearbyViewModel(
            hikeId = hikeId,
            here = here,
            settings = FakeUserSettingsRepository(settingsFlowOverride = heldSettings),
            pointSource = pointSource,
            overlayState = overlayState,
            mapClaimCoordinator = mapClaimCoordinator
        )
        val routeKey = PlacesNearbyRoute(hikeId, here.latitude, here.longitude)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            val openingCommand = mapClaimCoordinator.pendingCameraCommand.value
            assertThat(openingCommand).isInstanceOf(MapCameraCommand.FitBounds::class.java)
            assertThat(checkNotNull(overlayState.claimFor(routeKey)).overlay.allowLongPressDrop).isTrue()
            assertThat(pointSource.searchCount).isEqualTo(0)
            assertThat(pointSource.cachedReadCount).isEqualTo(0)

            mapClaimCoordinator.consumeCameraCommand(checkNotNull(openingCommand).id)
            heldSettings.emit(
                UserSettings(
                    hiddenPlaceSymbols = TrailPointQuery.searchableSymbols
                        .filter { it != TrailPlaceSymbol.SUMMIT }
                        .toSet()
                )
            )
            advanceUntilIdle()

            val loaded = expectMostRecentItem()
            assertThat(mapClaimCoordinator.pendingCameraCommand.value).isNull()
            assertThat(pointSource.searchCount).isEqualTo(1)
            assertThat(pointSource.cachedReadCount).isEqualTo(1)
            assertThat(pointSource.lastRequestedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(pointSource.lastCachedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(loaded.entries.map { it.entry.row.place.name })
                .containsExactly(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(loaded.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(loaded.entries.map { it.id })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun allKindsOffMakesNoRequestOnOpenAndRemembersOpeningAreaWhenFirstKindIsEnabled() = runTest {
        val here = GeoCoordinate(47.62, 12.97)
        val overlayState = TrailPlacesOverlayState()
        val mapClaimCoordinator = MapClaimCoordinator()
        val settings = FakeUserSettingsRepository(
            initialSettings = UserSettings(hiddenPlaceSymbols = TrailPointQuery.searchableSymbols.toSet())
        )
        val pointSource = offlineCrowdedValleySource(here)
        // Zoomed-out camera tracker returns no searchable area, proving the opening area is remembered.
        val viewModel = nearbyViewModel(
            hikeId = HikeId("rec-all-off"),
            here = here,
            settings = settings,
            pointSource = pointSource,
            overlayState = overlayState,
            mapClaimCoordinator = mapClaimCoordinator,
            zoom = 8.0
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            val openingCommand = mapClaimCoordinator.pendingCameraCommand.value
            assertThat(openingCommand).isInstanceOf(MapCameraCommand.FitBounds::class.java)
            assertThat(pointSource.searchCount).isEqualTo(0)
            assertThat(pointSource.cachedReadCount).isEqualTo(0)
            val allOff = expectMostRecentItem()
            assertThat(allOff.entries).isEmpty()
            assertThat(allOff.needsKind).isTrue()
            assertThat(candidatePinIds(overlayState)).isEmpty()

            mapClaimCoordinator.consumeCameraCommand(checkNotNull(openingCommand).id)
            settings.setPlaceSymbolVisible(TrailPlaceSymbol.SUMMIT, visible = true)
            advanceUntilIdle()

            val enabled = expectMostRecentItem()
            assertThat(enabled.needsKind).isFalse()
            assertThat(mapClaimCoordinator.pendingCameraCommand.value).isNull()
            assertThat(pointSource.searchCount).isEqualTo(1)
            assertThat(pointSource.cachedReadCount).isEqualTo(1)
            assertThat(pointSource.lastRequestedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(pointSource.lastCachedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(enabled.entries.map { it.entry.row.place.name })
                .containsExactly(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(enabled.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(enabled.entries.map { it.id })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun switchingEveryKindOffAfterASearchNeedsAKindUntilOneIsBackOn() = runTest {
        for (outage in listOf(null, PlaceSearchOutage.OFFLINE)) {
            val settings = FakeUserSettingsRepository()
            val viewModel = nearbyViewModel(
                hikeId = HikeId("rec-switched-off"),
                here = GeoCoordinate(47.7188, 12.8311),
                settings = settings,
                pointSource = FakeTrailPointSource(nextOutage = outage),
                overlayState = TrailPlacesOverlayState()
            )
            viewModel.uiState.test {
                advanceUntilIdle()
                val searched = expectMostRecentItem()
                assertThat(searched.outage).isEqualTo(outage)
                assertThat(searched.needsKind).isFalse()

                TrailPointQuery.searchableSymbols.forEach { settings.setPlaceSymbolVisible(it, visible = false) }
                advanceUntilIdle()
                val allOff = expectMostRecentItem()
                assertThat(allOff.needsKind).isTrue()
                assertThat(allOff.entries).isEmpty()

                settings.setPlaceSymbolVisible(TrailPlaceSymbol.SUMMIT, visible = true)
                advanceUntilIdle()
                assertThat(expectMostRecentItem().needsKind).isFalse()
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    private fun offlineCrowdedValleySource(center: GeoCoordinate): FakeTrailPointSource = FakeTrailPointSource(
        placesList = emptyList(),
        cachedList = FakeTrailPointSource.crowdedValley(center = center, summitNorthMeters = 800.0),
        nextOutage = PlaceSearchOutage.OFFLINE
    )

    @Suppress("LongParameterList")
    private fun nearbyViewModel(
        hikeId: HikeId,
        here: GeoCoordinate,
        settings: FakeUserSettingsRepository,
        pointSource: FakeTrailPointSource,
        overlayState: TrailPlacesOverlayState,
        mapClaimCoordinator: MapClaimCoordinator = MapClaimCoordinator(),
        zoom: Double = 14.0,
        savedState: SavedStateHandle = SavedStateHandle(),
        places: List<TrailPoint> = emptyList()
    ): PlacesNearbyViewModel = PlacesNearbyViewModel(
        savedState = savedState,
        rawHikeId = hikeId.value,
        initialLatitude = here.latitude,
        initialLongitude = here.longitude,
        hikeRepository = FakeHikeRepository(
            listOf(
                Hike(
                    id = hikeId,
                    title = "Morning Walk",
                    distanceMeters = 0.0,
                    dateEpochMillis = 10_000L,
                    places = places
                )
            )
        ),
        userSettingsRepository = settings,
        recordingController = FakeRecordingController(),
        trailPointSource = pointSource,
        wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
        mapClaimCoordinator = mapClaimCoordinator,
        mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = zoom)) },
        trailPlacesOverlayState = overlayState,
        photoCaptureController = PhotoCaptureController()
    )

    private fun candidatePinIds(overlayState: TrailPlacesOverlayState): List<String> =
        overlayState.claims.value.values.single().overlay.candidates.map { it.id }

    @Test
    fun longPressWhileSettingsAreStillReadingOpensAddPlaceAtOnceAndPinsFollowOnceRead() = runTest {
        val hikeId = HikeId("rec-3")
        val here = GeoCoordinate(47.7188, 12.8311)
        val heldSettings = MutableSharedFlow<UserSettings>(replay = 1)
        val overlayState = TrailPlacesOverlayState()
        val savedOwn = TrailPoint(id = "own-1", hikeId = hikeId, coordinate = here, name = "Boathouse")
        val viewModel = PlacesNearbyViewModel(
            savedState = SavedStateHandle(),
            rawHikeId = hikeId.value,
            initialLatitude = here.latitude,
            initialLongitude = here.longitude,
            hikeRepository = FakeHikeRepository(
                listOf(
                    Hike(
                        id = hikeId,
                        title = "Morning Walk",
                        distanceMeters = 0.0,
                        dateEpochMillis = 10_000L,
                        places = listOf(savedOwn)
                    )
                )
            ),
            userSettingsRepository = FakeUserSettingsRepository(settingsFlowOverride = heldSettings),
            recordingController = FakeRecordingController(),
            trailPointSource = FakeTrailPointSource(),
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 15.0)) },
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController()
        )
        val routeKey = PlacesNearbyRoute(hikeId, here.latitude, here.longitude)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // The settings have not been read yet, but the map already takes a long press here.
            val early = checkNotNull(overlayState.claimFor(routeKey))
            assertThat(early.overlay.allowLongPressDrop).isTrue()
            assertThat(early.overlay.pins).isEmpty()
            val dropped = GeoCoordinate(47.7200, 12.8330)
            viewModel.haptics.test {
                checkNotNull(early.handler).onLongPressMap(dropped)
                assertThat(awaitItem()).isEqualTo(InteractionHaptic.PIN_DROPPED)
            }

            // Add Place opens from the drop before the settings have been read.
            assertThat(viewModel.pendingLongPressCoordinate.value).isEqualTo(dropped)
            viewModel.consumeLongPressCoordinate()
            assertThat(viewModel.pendingLongPressCoordinate.value).isNull()

            heldSettings.emit(UserSettings())
            advanceUntilIdle()

            expectMostRecentItem()
            assertThat(viewModel.pendingLongPressCoordinate.value).isNull()
            val loaded = checkNotNull(overlayState.claimFor(routeKey))
            assertThat(loaded.overlay.pins.map { it.id }).containsExactly("own-1")
            assertThat(loaded.handler).isSameInstanceAs(early.handler)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun failedPlaceFilterSaveKeepsLastSavedFilterSkipsWidenedSearchAndRecoversOnRetry() = runTest {
        val hikeId = HikeId("rec-fail")
        val here = GeoCoordinate(47.7188, 12.8311)
        val settingsRepo = FakeUserSettingsRepository(
            initialSettings = UserSettings(hiddenPlaceSymbols = setOf(TrailPlaceSymbol.SUMMIT))
        )
        val pointSource = FakeTrailPointSource()
        val recordingController = FakeRecordingController()
        recordingController.start()
        val overlayState = TrailPlacesOverlayState()
        val viewModel = activeWalkViewModel(hikeId, here, settingsRepo, recordingController, pointSource, overlayState)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            // Search the visible area with the saved filter (SUMMIT hidden) so turning SUMMIT on widens it.
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            val searchesBefore = pointSource.searchCount
            val entriesBefore = loaded.entries.map { it.id }
            val pinsBefore = overlayState.claims.value.values.single().overlay.candidates.map { it.id }
            assertThat(loaded.shownSymbols).doesNotContain(TrailPlaceSymbol.SUMMIT)

            // Failing toggle to turn SUMMIT on: must not crash, must revert chip, must not widen search.
            settingsRepo.nextWriteFailure = IOException("storage full")
            viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = true)
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.failedFilterSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(failed.shownSymbols).doesNotContain(TrailPlaceSymbol.SUMMIT)
            assertThat(failed.entries.map { it.id }).isEqualTo(entriesBefore)
            assertThat(overlayState.claims.value.values.single().overlay.candidates.map { it.id }).isEqualTo(pinsBefore)
            assertThat(pointSource.searchCount).isEqualTo(searchesBefore)
            assertThat(recordingController.state.value.isActive).isTrue()

            // Retry saves SUMMIT, clears the failure, and only now triggers the widened search.
            viewModel.onRetryFilterSave()
            advanceUntilIdle()

            val retried = expectMostRecentItem()
            assertThat(retried.failedFilterSymbols).isEmpty()
            assertThat(retried.shownSymbols).contains(TrailPlaceSymbol.SUMMIT)
            assertThat(settingsRepo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.SUMMIT)
            assertThat(pointSource.searchCount).isGreaterThan(searchesBefore)

            // Dismiss clears a subsequent failure without changing saved settings.
            settingsRepo.nextWriteFailure = IOException("storage full")
            viewModel.onToggleSymbol(TrailPlaceSymbol.WATER, visible = false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedFilterSymbols).containsExactly(TrailPlaceSymbol.WATER)

            viewModel.onDismissFilterSaveError()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedFilterSymbols).isEmpty()
            assertThat(settingsRepo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.WATER)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun activeWalkViewModel(
        hikeId: HikeId,
        here: GeoCoordinate,
        settingsRepo: FakeUserSettingsRepository,
        recordingController: FakeRecordingController,
        pointSource: FakeTrailPointSource,
        overlayState: TrailPlacesOverlayState
    ) = PlacesNearbyViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = hikeId.value,
        initialLatitude = here.latitude,
        initialLongitude = here.longitude,
        hikeRepository = FakeHikeRepository(
            listOf(Hike(id = hikeId, title = "Active Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
        ),
        userSettingsRepository = settingsRepo,
        recordingController = recordingController,
        trailPointSource = pointSource,
        wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
        mapClaimCoordinator = MapClaimCoordinator(),
        mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 15.0)) },
        trailPlacesOverlayState = overlayState,
        photoCaptureController = PhotoCaptureController()
    )

    @Test
    fun compactAndSidePanelAtSameZoomToggleZoomHintWithoutPanQueriesAndSearchTheProjectedCorner() = runTest {
        val camera = MapCameraState(center = CORNER_CENTER, zoom = 10.6)
        val compact = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 411.dp,
            viewportHeight = 891.dp,
            usablePadding = PaddingValues(top = 80.dp, bottom = 450.dp),
            layoutDirection = LayoutDirection.Ltr
        )!!
        val sidePanel = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 1_280.dp,
            viewportHeight = 800.dp,
            usablePadding = PaddingValues(start = 360.dp, top = 24.dp, bottom = 24.dp),
            layoutDirection = LayoutDirection.Ltr
        )!!
        val cameraTracker = MapCameraTracker().apply {
            update(camera)
            updateVisibleRegion(compact)
        }
        val overlayState = TrailPlacesOverlayState()
        val pointSource = FakeTrailPointSource(placesList = listOf(EDGE_PEAK), cachedList = listOf(EDGE_PEAK))
        val viewModel = cornerViewModel(CORNER_CENTER, pointSource, cameraTracker, overlayState)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val searchesAfterOpen = pointSource.searchCount
            assertThat(expectMostRecentItem().isZoomedOutTooFar).isFalse()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isTrue()

            // Switching to side-panel geometry at the same zoom toggles the zoom-limit hint without querying.
            cameraTracker.updateVisibleRegion(sidePanel)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isZoomedOutTooFar).isTrue()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isFalse()

            // Panning / updating the visible region must never issue a search query on its own.
            cameraTracker.update(MapCameraState(center = CORNER_CENTER, zoom = 14.0))
            cameraTracker.updateVisibleRegion(CORNER_REGION)
            advanceUntilIdle()
            assertThat(pointSource.searchCount).isEqualTo(searchesAfterOpen)
            assertThat(expectMostRecentItem().isZoomedOutTooFar).isFalse()

            // Online Search This Area sends the projected bounds and returns the corner peak; list & pins agree.
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val online = expectMostRecentItem()
            assertThat(pointSource.lastRequestedArea?.bounds).isEqualTo(CORNER_BOUNDS)
            assertThat(online.entries.map { it.entry.row.place.name }).containsExactly("Edge")
            assertThat(candidatePinIds(overlayState)).isEqualTo(online.entries.map { it.id })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun offlineSearchThisAreaReadsTheCacheForTheSameProjectedBounds() = runTest {
        // A fresh sheet opened far away holds nothing until the pill reads the cache for the visible bounds.
        val offlineTracker = MapCameraTracker().apply {
            update(MapCameraState(center = CORNER_CENTER, zoom = 14.0))
            updateVisibleRegion(CORNER_REGION)
        }
        val offlineOverlay = TrailPlacesOverlayState()
        val offlineSource = FakeTrailPointSource(
            placesList = emptyList(),
            cachedList = listOf(EDGE_PEAK),
            nextOutage = PlaceSearchOutage.OFFLINE
        )
        val offlineViewModel = cornerViewModel(GeoCoordinate(0.0, 0.0), offlineSource, offlineTracker, offlineOverlay)
        offlineViewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().entries).isEmpty()
            assertThat(candidatePinIds(offlineOverlay)).isEmpty()

            offlineViewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val offline = expectMostRecentItem()
            assertThat(offlineSource.lastRequestedArea?.bounds).isEqualTo(CORNER_BOUNDS)
            assertThat(offlineSource.lastCachedArea?.bounds).isEqualTo(CORNER_BOUNDS)
            assertThat(offline.entries.map { it.entry.row.place.name }).containsExactly("Edge")
            assertThat(candidatePinIds(offlineOverlay)).isEqualTo(offline.entries.map { it.id })
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun cornerViewModel(
        opening: GeoCoordinate,
        pointSource: FakeTrailPointSource,
        cameraTracker: MapCameraTracker,
        overlayState: TrailPlacesOverlayState
    ) = PlacesNearbyViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = CORNER_HIKE.value,
        initialLatitude = opening.latitude,
        initialLongitude = opening.longitude,
        hikeRepository = FakeHikeRepository(
            listOf(Hike(id = CORNER_HIKE, title = "Corner Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
        ),
        userSettingsRepository = FakeUserSettingsRepository(),
        recordingController = FakeRecordingController(),
        trailPointSource = pointSource,
        wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
        mapClaimCoordinator = MapClaimCoordinator(),
        mapCameraTracker = cameraTracker,
        trailPlacesOverlayState = overlayState,
        photoCaptureController = PhotoCaptureController()
    )

    private companion object {
        val CORNER_HIKE = HikeId("rec-corner")
        val CORNER_CENTER = GeoCoordinate(47.62, 12.97)

        // The box a live search of a zoom-14 camera here asks for; its corner is outside the inscribed circle.
        val CORNER_BOUNDS =
            GeoBoundingBox(southLat = 47.60889, westLon = 12.95352, northLat = 47.63111, eastLon = 12.98648)
        val CORNER_REGION = MapVisibleRegion(
            center = CORNER_CENTER,
            bounds = CORNER_BOUNDS,
            latitudeDelta = CORNER_BOUNDS.northLat - CORNER_BOUNDS.southLat,
            longitudeDelta = CORNER_BOUNDS.eastLon - CORNER_BOUNDS.westLon
        )
        val EDGE_PEAK = TrailPoint(
            id = "osm-node-23",
            hikeId = CORNER_HIKE,
            coordinate = GeoCoordinate(47.630008, 12.984848),
            name = "Edge",
            symbol = TrailPlaceSymbol.SUMMIT.rawValue
        )
    }
}
