package app.openhikes.shell

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.CommunityStagingManager
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocus
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.model.CuratedTrailTitleAnswer
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.model.MapSearchFailure
import app.openhikes.core.model.MapSearchFailureReason
import app.openhikes.core.model.MapSearchResult
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakeMapPlaceSearchSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeStopPlaceSearchSource
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.feature.community.CommunityTitleSearchController
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HomeSearchViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val berchtesgaden = MapPlaceSuggestion(
        id = "p-berchtesgaden",
        title = "Berchtesgaden",
        subtitle = "Bavaria, Germany",
        coordinate = GeoCoordinate(47.6302, 13.0018),
        bounds = GeoBoundingBox(47.600, 12.960, 47.660, 13.045),
        suggestedZoom = MapPlaceSuggestion.CITY_PLACE_ZOOM
    )
    private val watzmann = MapPlaceSuggestion(
        id = "p-watzmann",
        title = "Watzmann",
        subtitle = "Berchtesgaden Alps",
        coordinate = GeoCoordinate(47.5546, 12.9221),
        suggestedZoom = MapPlaceSuggestion.DEFAULT_PLACE_ZOOM
    )

    @Test
    fun ranksHikesStreamsCommunityAndPlaceMatchesAndSuppressesCommittedEcho() = runTest {
        val harness = createHarness(
            hikes = listOf(
                sampleHike("h-1", "Zermatt Ridge"),
                sampleHike("h-2", "Ridge Loop")
            ),
            places = listOf(berchtesgaden, watzmann)
        )
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onQueryChanged("ridge")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)

        assertThat(harness.viewModel.uiState.value.matchingHikes.map { it.displayTitle })
            .containsExactly("Ridge Loop", "Zermatt Ridge")
            .inOrder()
        assertThat(harness.viewModel.uiState.value.matchingCommunityListings.map { it.title })
            .containsExactly("Grünstein Ridge")

        harness.viewModel.onQueryChanged("Berchtes")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(harness.viewModel.uiState.value.placeSuggestions).containsExactly(berchtesgaden)
        val suggestCountBeforePick = harness.placeSource.suggestRequests.size

        var updatedText = ""
        var framed: MapPlaceSuggestion? = null
        harness.viewModel.onSelectPlace(
            place = berchtesgaden,
            onUpdateSearchText = { updatedText = it },
            onPlaceFramed = { framed = it }
        )
        // Echo from writing the tapped place's title back into the search field must not re-query.
        harness.viewModel.onQueryChanged(updatedText)
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)

        assertThat(updatedText).isEqualTo("Berchtesgaden")
        assertThat(framed).isEqualTo(berchtesgaden)
        assertThat(harness.placeSource.suggestRequests.size).isEqualTo(suggestCountBeforePick)
        assertThat(harness.claimCoordinator.pendingCameraCommand.value)
            .isInstanceOf(MapCameraCommand.FitBounds::class.java)
        assertThat(harness.weatherRepository.focusedPlaces)
            .containsExactly(berchtesgaden.bounds!!.center to "Berchtesgaden")
        collector.cancel()
    }

    @Test
    fun rowLinesGiveEverySavedHikeItsOwnLineForTheYourHikesRows() = runTest {
        val harness = createHarness(hikes = listOf(sampleHike("h-1", "Zermatt Ridge")))
        val collector = backgroundScope.launch { harness.viewModel.rowLines.collect {} }

        harness.advanceAll(0L)

        val line = harness.viewModel.rowLines.value.getValue(HikeId("h-1"))
        assertThat(line.runs).hasSize(1)
        assertThat(line.runs.single()).hasSize(2)
        collector.cancel()
    }

    @Test
    fun submitQueryResolvesPointPlaceFocusesWeatherAndSurfacesFailures() = runTest {
        val harness = createHarness(places = listOf(watzmann))
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onSubmitQuery("Watzmann")
        harness.advanceAll(50L)

        assertThat(harness.openedPlaces.single().title).isEqualTo("Watzmann")
        assertThat(harness.openedPlaces.single().coordinate).isEqualTo(watzmann.coordinate)
        val cameraCommand = harness.claimCoordinator.pendingCameraCommand.value
        assertThat(cameraCommand).isInstanceOf(MapCameraCommand.MoveTo::class.java)
        assertThat((cameraCommand as MapCameraCommand.MoveTo).center).isEqualTo(watzmann.coordinate)
        assertThat(cameraCommand.zoom).isEqualTo(watzmann.suggestedZoom)
        assertThat(harness.weatherRepository.focusedPlaces).containsExactly(watzmann.coordinate to "Watzmann")

        harness.placeSource.forcedFailure = MapSearchFailureReason.OFFLINE
        harness.viewModel.onSubmitQuery("Budapest")
        harness.advanceAll(50L)
        assertThat(harness.viewModel.uiState.value.searchFailure)
            .isEqualTo(MapSearchFailure(MapSearchFailureReason.OFFLINE))

        harness.viewModel.onDismissSearchFailure()
        harness.advanceAll(10L)
        assertThat(harness.viewModel.uiState.value.searchFailure).isNull()
        collector.cancel()
    }

    @Test
    fun selectingHikeClearsSearchAndSelectingCommunityListingOpensSavedOrPreview() = runTest {
        val trail = CommunityTestFixtures.almbachklammTrail()
        val importedHike = sampleHike("h-imported", trail.title, importedFromListingId = trail.listingId)
        val harness = createHarness(hikes = listOf(importedHike))
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onQueryChanged("Almbach")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)

        var openedSavedId: HikeId? = null
        var openedPreviewId: String? = null
        harness.viewModel.onSelectCommunityListing(
            listing = trail.toListing(),
            onOpenSavedHike = { openedSavedId = it },
            onOpenPreview = { openedPreviewId = it }
        )
        assertThat(openedSavedId).isEqualTo(importedHike.id)
        assertThat(openedPreviewId).isNull()

        val unsavedTrail = CommunityTestFixtures.gruensteinTrail()
        harness.viewModel.onSelectCommunityListing(
            listing = unsavedTrail.toListing(),
            onOpenSavedHike = { openedSavedId = it },
            onOpenPreview = { openedPreviewId = it }
        )
        assertThat(openedPreviewId).isEqualTo(unsavedTrail.listingId)

        var cleared = false
        var openedHike: HikeId? = null
        harness.viewModel.onSelectHike(
            hikeId = importedHike.id,
            onClearSearch = { cleared = true },
            onOpenHike = { openedHike = it },
            onOpenRecording = {}
        )
        harness.advanceAll(10L)
        assertThat(cleared).isTrue()
        assertThat(openedHike).isEqualTo(importedHike.id)
        assertThat(harness.viewModel.uiState.value.query).isEmpty()
        collector.cancel()
    }

    @Test
    fun refocusAfterPanRequeriesCommunityTitlesForNewMapArea() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onQueryChanged("Ridge")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(harness.curatedSource.requestedTitleAreas).hasSize(1)

        // Refocus over the same map asks nothing more.
        harness.viewModel.onSearchFocusChanged(focused = true, currentQuery = "Ridge")
        harness.advanceAll(10L)
        assertThat(harness.curatedSource.requestedTitleAreas).hasSize(1)

        // Panning to a new valley and refocusing asks again around the new center.
        val movedCenter = GeoCoordinate(47.497, 19.040)
        harness.cameraTracker.update(MapCameraState(center = movedCenter, zoom = 12.0))
        harness.viewModel.onSearchFocusChanged(focused = true, currentQuery = "Ridge")
        harness.advanceAll(10L)
        assertThat(harness.curatedSource.requestedTitleAreas).hasSize(2)
        assertThat(harness.curatedSource.requestedTitleAreas.last()?.center).isEqualTo(movedCenter)
        collector.cancel()
    }

    @Test
    fun aSearchTakenOverByTheOtherFieldIsNotAskedForAgain() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val answer = CompletableDeferred<Unit>()
        harness.curatedSource.titleAnswerProvider = { _, _, _ ->
            answer.await()
            CuratedTrailTitleAnswer(listOf(CommunityTestFixtures.gruensteinTrail()))
        }
        harness.viewModel.onQueryChanged("Ridge")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)

        // The side panel leaves another part of the same map in sight, while the search is under way.
        harness.cameraTracker.update(MapCameraState(center = GeoCoordinate(47.674, 13.077), zoom = 12.5))
        harness.viewModel.onSearchFocusChanged(focused = false, currentQuery = "Ridge")
        harness.viewModel.onSearchFocusChanged(focused = true, currentQuery = "Ridge", isTakenOver = true)
        answer.complete(Unit)
        harness.advanceAll(10L)
        assertThat(harness.curatedSource.requestedQueries).containsExactly("Ridge")
        assertThat(harness.viewModel.uiState.value.matchingCommunityListings.map { it.title })
            .containsExactly("Grünstein Ridge")

        // A letter typed as the window turned has not been asked about yet.
        harness.viewModel.onSearchFocusChanged(focused = true, currentQuery = "Ridges", isTakenOver = true)
        harness.advanceAll(10L)
        assertThat(harness.curatedSource.requestedQueries).containsExactly("Ridge", "Ridges").inOrder()
        collector.cancel()
    }

    /** The store lives as long as the process, which a recording keeps going after its activity is closed. */
    @Test
    fun aNewSearchStartsWithoutTheTrailsAnEarlierActivityFound() = runTest {
        val harness = createHarness()
        harness.viewModel.onQueryChanged("Almbach")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(harness.sessionStore.matchingListings.value).hasSize(1)

        val reopened = harness.newViewModel()
        val collector = backgroundScope.launch { reopened.uiState.collect {} }
        reopened.onQueryChanged("")
        harness.advanceAll(10L)
        assertThat(reopened.uiState.value.isBrowsingCommunity).isFalse()
        assertThat(reopened.uiState.value.matchingCommunityListings).isEmpty()

        // The same name typed again is the search they belong to.
        reopened.onQueryChanged("Almbach")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(reopened.uiState.value.matchingCommunityListings.map { it.title })
            .containsExactly("Almbachklamm Trail")
        assertThat(harness.curatedSource.requestedQueries).containsExactly("Almbach")
        collector.cancel()
    }

    @Test
    fun changingQueryCancelsPendingSubmissionAndIgnoresLateSuccessOrFailure() = runTest {
        val harness = createHarness(places = listOf(berchtesgaden, watzmann))
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        val firstPending = CompletableDeferred<MapSearchResult>()
        harness.placeSource.resolveProvider = { _, _ ->
            withContext(NonCancellable) { firstPending.await() }
        }
        harness.viewModel.onQueryChanged("Watzmann")
        harness.viewModel.onSubmitQuery("Watzmann")
        harness.advanceAll(10L)
        assertThat(harness.viewModel.uiState.value.isSubmittingPlace).isTrue()

        harness.viewModel.onQueryChanged("Berchtesgaden")
        harness.advanceAll(10L)
        assertThat(harness.viewModel.uiState.value.isSubmittingPlace).isFalse()

        // Even a late non-cancellable response for Watzmann must not apply effects to Berchtesgaden.
        firstPending.complete(MapSearchResult.Found(watzmann))
        harness.advanceAll(50L)
        assertThat(harness.openedPlaces).isEmpty()
        assertThat(harness.claimCoordinator.pendingCameraCommand.value).isNull()
        assertThat(harness.weatherRepository.focusedPlaces).isEmpty()
        assertThat(harness.viewModel.uiState.value.searchFailure).isNull()

        val secondPending = CompletableDeferred<MapSearchResult>()
        harness.placeSource.resolveProvider = { _, _ ->
            withContext(NonCancellable) { secondPending.await() }
        }
        harness.viewModel.onSubmitQuery("Berchtesgaden")
        harness.advanceAll(10L)
        assertThat(harness.viewModel.uiState.value.isSubmittingPlace).isTrue()

        harness.viewModel.onQueryChanged("Königssee")
        harness.advanceAll(10L)
        assertThat(harness.viewModel.uiState.value.isSubmittingPlace).isFalse()

        secondPending.complete(MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.OFFLINE)))
        harness.advanceAll(50L)
        assertThat(harness.viewModel.uiState.value.searchFailure).isNull()
        collector.cancel()
    }

    @Test
    fun openingACommunityTrailDropsALookupStillUnderWay() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val pending = harness.submitAndHold("Grünstein")
        assertThat(harness.viewModel.uiState.value.isSubmittingPlace).isTrue()

        var openedPreviewId: String? = null
        val trail = CommunityTestFixtures.gruensteinTrail()
        harness.viewModel.onSelectCommunityListing(
            listing = trail.toListing(),
            onOpenSavedHike = {},
            onOpenPreview = { openedPreviewId = it }
        )
        harness.advanceAll(10L)
        assertThat(openedPreviewId).isEqualTo(trail.listingId)
        assertThat(harness.viewModel.uiState.value.isSubmittingPlace).isFalse()

        pending.complete(MapSearchResult.Found(watzmann))
        harness.advanceAll(50L)

        assertThat(harness.openedPlaces).isEmpty()
        assertThat(harness.claimCoordinator.pendingCameraCommand.value).isNull()
        assertThat(harness.weatherRepository.focusedPlaces).isEmpty()
        collector.cancel()
    }

    @Test
    fun anythingTheHikerChoosesMeanwhileDropsTheAnswerWhetherAPlaceOrAFailure() = runTest {
        val newerChoices = mapOf<String, suspend (TestHarness) -> Unit>(
            "opened another screen" to { it.focusGate.observe(SEARCHING.copy(screens = listOf("home", "hike"))) },
            "opened another screen and came back" to {
                it.focusGate.observe(SEARCHING.copy(screens = listOf("home", "hike")))
                it.focusGate.observe(SEARCHING)
            },
            "left the search" to { it.focusGate.observe(SEARCHING.copy(isSearching = false)) },
            "followed a notification" to { it.focusGate.noteChoice() },
            "opened a GPX file" to { it.focusGate.claim(underWay = null) },
            "started a recording" to { it.recordingController.start() },
            "started a trail" to { it.walkController.startByHand(HikeId("h-1")) },
            "cleared the search" to { it.viewModel.onClearSearch() },
            "typed on" to { it.viewModel.onQueryChanged("Watzmannhaus") }
        )
        val answers = listOf(
            MapSearchResult.Found(watzmann),
            MapSearchResult.Failed(MapSearchFailure(MapSearchFailureReason.OFFLINE))
        )
        for ((choice, choose) in newerChoices) {
            for (answer in answers) {
                val harness = createHarness(hikes = listOf(sampleHike("h-1", "Zermatt Ridge")))
                val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
                val pending = harness.submitAndHold("Watzmann")

                choose(harness)
                harness.advanceAll(10L)
                assertWithMessage("$choice stops the lookup").that(harness.isLookupUnderWay()).isFalse()
                pending.complete(answer)
                harness.advanceAll(50L)

                assertWithMessage(choice).that(harness.openedPlaces).isEmpty()
                assertWithMessage(choice).that(harness.claimCoordinator.pendingCameraCommand.value).isNull()
                assertWithMessage(choice).that(harness.weatherRepository.focusedPlaces).isEmpty()
                assertWithMessage(choice).that(harness.viewModel.uiState.value.searchFailure).isNull()
                assertWithMessage(choice).that(harness.viewModel.uiState.value.isSubmittingPlace).isFalse()
                collector.cancel()
            }
        }
    }

    @Test
    fun aRotationMeanwhileLetsThePlaceOpenOnceInTheHomeScreenThatReplacedTheOldOne() = runTest {
        val harness = createHarness()
        val pending = harness.submitAndHold("Watzmann")

        // The recreated shell reports the same back stack and the same open search it restored.
        harness.leaveHome()
        harness.focusGate.observe(SEARCHING.copy())
        pending.complete(MapSearchResult.Found(watzmann))
        harness.advanceAll(50L)
        assertThat(harness.openedPlaces).isEmpty()

        harness.showHome()
        harness.advanceAll(10L)
        assertThat(harness.openedPlaces).containsExactly(watzmann)
        assertThat(harness.claimCoordinator.pendingCameraCommand.value)
            .isInstanceOf(MapCameraCommand.MoveTo::class.java)

        harness.leaveHome()
        harness.showHome()
        harness.advanceAll(10L)
        assertThat(harness.openedPlaces).containsExactly(watzmann)
    }

    @Test
    fun aChoiceMadeAfterTheAnswerButBeforeTheHomeScreenTookItStillWins() = runTest {
        val harness = createHarness()
        val pending = harness.submitAndHold("Watzmann")

        // The answer came with the app in the background, and the hiker returned through a widget.
        harness.leaveHome()
        pending.complete(MapSearchResult.Found(watzmann))
        harness.advanceAll(50L)
        harness.focusGate.noteChoice()
        harness.showHome()
        harness.advanceAll(10L)

        assertThat(harness.openedPlaces).isEmpty()
        assertThat(harness.claimCoordinator.pendingCameraCommand.value).isNull()
    }

    @Test
    fun aResizeKeepsAPendingSuggestionUntilTheHikerMovesTheMap() = runTest {
        val harness = createHarness()
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val answer = CompletableDeferred<List<MapPlaceSuggestion>>()
        harness.placeSource.suggestProvider = { _, _ -> answer.await() }
        harness.viewModel.onQueryChanged("Watzmann")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        harness.viewModel.onSearchFocusChanged(false, "Watzmann")
        harness.cameraTracker.update(MapCameraState(center = GeoCoordinate(47.674, 13.077), zoom = 12.5))
        harness.viewModel.onSearchFocusChanged(true, "Watzmann", isTakenOver = true)
        answer.complete(listOf(watzmann))
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(harness.viewModel.uiState.value.placeSuggestions).containsExactly(watzmann)
        assertThat(harness.placeSource.suggestRequests).hasSize(1)

        harness.cameraTracker.onUserCameraGesture()
        harness.cameraTracker.update(MapCameraState(center = GeoCoordinate(47.5, 19.04), zoom = 12.0))
        harness.viewModel.onSearchFocusChanged(true, "Watzmann", isTakenOver = true)
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(harness.placeSource.suggestRequests).hasSize(2)
        collector.cancel()
    }

    @Test
    fun editingQueryClearsStalePlaceSuggestionsAndPanRefocusRefreshesForNewViewport() = runTest {
        val budapestPlace = MapPlaceSuggestion(
            id = "p-budapest",
            title = "Berchtesgaden Café",
            subtitle = "Budapest, Hungary",
            coordinate = GeoCoordinate(47.4979, 19.0402),
            suggestedZoom = MapPlaceSuggestion.DEFAULT_PLACE_ZOOM
        )
        val harness = createHarness(places = listOf(berchtesgaden, watzmann))
        harness.placeSource.suggestProvider = { query, region ->
            when {
                query == "Watzmann" -> listOf(watzmann)
                region != null && region.center.longitude > 18.0 -> listOf(budapestPlace)
                else -> listOf(berchtesgaden)
            }
        }
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onQueryChanged("Berchtes")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(harness.viewModel.uiState.value.placeSuggestions).containsExactly(berchtesgaden)

        // Changing text immediately clears Berchtesgaden before the debounce fires.
        harness.viewModel.onQueryChanged("Watzmann")
        harness.advanceAll(50L)
        assertThat(harness.viewModel.uiState.value.placeSuggestions).isEmpty()
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS)
        assertThat(harness.viewModel.uiState.value.placeSuggestions).containsExactly(watzmann)

        // Load Berchtes in Bavaria, then unfocus, pan to Budapest, and refocus with the same text.
        harness.viewModel.onQueryChanged("Berchtes")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(harness.viewModel.uiState.value.placeSuggestions).containsExactly(berchtesgaden)
        val requestsBeforeRefocus = harness.placeSource.suggestRequests.size

        // Refocusing over the same viewport reuses standing suggestions without re-querying.
        harness.viewModel.onSearchFocusChanged(focused = false, currentQuery = "Berchtes")
        harness.viewModel.onSearchFocusChanged(focused = true, currentQuery = "Berchtes")
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
        assertThat(harness.placeSource.suggestRequests.size).isEqualTo(requestsBeforeRefocus)
        assertThat(harness.viewModel.uiState.value.placeSuggestions).containsExactly(berchtesgaden)

        // Panning to Budapest and refocusing clears old suggestions and refreshes for the new region.
        val budapestCenter = GeoCoordinate(47.4979, 19.0402)
        harness.viewModel.onSearchFocusChanged(focused = false, currentQuery = "Berchtes")
        harness.cameraTracker.update(MapCameraState(center = budapestCenter, zoom = 12.0))
        harness.viewModel.onSearchFocusChanged(focused = true, currentQuery = "Berchtes")
        harness.advanceAll(50L)
        assertThat(harness.viewModel.uiState.value.placeSuggestions).isEmpty()
        harness.advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS)
        assertThat(harness.viewModel.uiState.value.placeSuggestions).containsExactly(budapestPlace)
        assertThat(harness.placeSource.suggestRequests.last().second?.center).isEqualTo(budapestCenter)
        collector.cancel()
    }

    @Test
    fun aLibraryThatCouldNotBeOpenedIsSaidRatherThanThatNoHikeMatches() = runTest {
        val harness = createHarness(libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY })
        val collector = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.viewModel.onQueryChanged("ridge")
        harness.advanceAll(0L)

        assertThat(harness.viewModel.uiState.value.query).isEqualTo("ridge")
        assertThat(harness.viewModel.uiState.value.isLibraryUnavailable).isTrue()
        collector.cancel()
    }

    private fun createHarness(
        hikes: List<Hike> = emptyList(),
        places: List<MapPlaceSuggestion> = emptyList(),
        libraryStorage: LibraryStorage = LibraryStorage.Durable
    ): TestHarness {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val curatedSource = FakeCuratedTrailSource(
            matchingTrails = listOf(
                CommunityTestFixtures.almbachklammTrail(),
                CommunityTestFixtures.gruensteinTrail()
            )
        )
        val cameraTracker = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(47.674, 13.019), zoom = 12.5))
        }
        val sessionScope = TestScope(mainDispatcherRule.testDispatcher)
        val sessionStore = CommunitySessionStore(
            context = context,
            curatedTrailSource = curatedSource,
            commonsPhotoSource = FakeCommonsPhotoSource(),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            stagingManager = CommunityStagingManager(context, mainDispatcherRule.testDispatcher),
            mapCameraTracker = cameraTracker,
            communityOverlayState = CommunityOverlayState(),
            applicationScope = sessionScope.backgroundScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        val claimCoordinator = MapClaimCoordinator()
        val placeSource = FakeMapPlaceSearchSource(places = places)
        val weatherRepository = FakeWeatherRepository()
        val focusGate = MapFocusGate().apply { observe(SEARCHING) }
        val recordingController = FakeRecordingController()
        val walkController = FakeTrailWalkController()
        val newViewModel = {
            HomeSearchViewModel(
                hikeRepository = FakeHikeRepository(initialHikes = hikes),
                userSettingsRepository = FakeUserSettingsRepository(),
                recordingController = recordingController,
                trailWalkController = walkController,
                mapClaimCoordinator = claimCoordinator,
                mapFocusGate = focusGate,
                communitySessionStore = sessionStore,
                mapPlaceSearchSource = placeSource,
                mapCameraTracker = cameraTracker,
                weatherRepository = weatherRepository,
                defaultDispatcher = mainDispatcherRule.testDispatcher,
                libraryStorage = libraryStorage
            )
        }
        return TestHarness(
            newViewModel = newViewModel,
            sessionStore = sessionStore,
            curatedSource = curatedSource,
            placeSource = placeSource,
            claimCoordinator = claimCoordinator,
            focusGate = focusGate,
            recordingController = recordingController,
            walkController = walkController,
            cameraTracker = cameraTracker,
            weatherRepository = weatherRepository,
            sessionScope = sessionScope
        ).apply { showHome() }
    }

    private fun sampleHike(id: String, title: String, importedFromListingId: String? = null): Hike = Hike(
        id = HikeId(id),
        title = title,
        dateEpochMillis = 1_767_225_600_000L,
        distanceMeters = 5_000.0,
        route = listOf(
            RouteCoordinate(47.720, 12.820),
            RouteCoordinate(47.725, 12.826)
        ),
        importedFromListingId = importedFromListingId
    )

    @Suppress("LongParameterList")
    private class TestHarness(
        /** Another activity's search in the same process, over the same [sessionStore]. */
        val newViewModel: () -> HomeSearchViewModel,
        val sessionStore: CommunitySessionStore,
        val curatedSource: FakeCuratedTrailSource,
        val placeSource: FakeMapPlaceSearchSource,
        val claimCoordinator: MapClaimCoordinator,
        val focusGate: MapFocusGate,
        val recordingController: FakeRecordingController,
        val walkController: FakeTrailWalkController,
        val cameraTracker: MapCameraTracker,
        val weatherRepository: FakeWeatherRepository,
        val sessionScope: TestScope
    ) {
        val viewModel = newViewModel()

        /** The places the home screen was handed to open, in order. */
        val openedPlaces = mutableListOf<MapPlaceSuggestion>()
        private var home: Job? = null
        private var lookup: Job? = null

        /** Whether the last lookup held with [submitAndHold] would still go on to a second request. */
        fun isLookupUnderWay(): Boolean = checkNotNull(lookup).isActive

        /** Stands in for the home screen, which takes a submitted search's answer when it sees one. */
        fun showHome() {
            home = sessionScope.backgroundScope.launch {
                viewModel.placeSearchAnswer.collect { answer ->
                    if (answer != null) viewModel.onPlaceSearchAnswered(openedPlaces::add)
                }
            }
        }

        fun leaveHome() {
            home?.cancel()
        }

        /** Submits [query] to a place source that answers when the test says, cancelled or not. */
        fun submitAndHold(query: String): CompletableDeferred<MapSearchResult> {
            val pending = CompletableDeferred<MapSearchResult>()
            placeSource.resolveProvider = { _, _ ->
                lookup = currentCoroutineContext().job
                withContext(NonCancellable) { pending.await() }
            }
            viewModel.onQueryChanged(query)
            viewModel.onSubmitQuery(query)
            advanceAll(CommunityTitleSearchController.DEFAULT_QUIET_PERIOD_MILLIS + 10L)
            return pending
        }

        fun advanceAll(millis: Long) {
            sessionScope.advanceTimeBy(millis)
            sessionScope.runCurrent()
        }
    }

    private companion object {
        val SEARCHING = MapFocus(screens = listOf("home"), isSearching = true)
    }
}
