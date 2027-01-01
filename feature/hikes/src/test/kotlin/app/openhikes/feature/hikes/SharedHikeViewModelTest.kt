package app.openhikes.feature.hikes

import androidx.lifecycle.ViewModelStore
import app.cash.turbine.Event
import app.cash.turbine.test
import app.openhikes.core.common.links.SharedHikeDocument
import app.openhikes.core.common.links.SharedHikeDocumentRead
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.SharedHikeRepository
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPlacePin
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.SharedHike
import app.openhikes.core.model.SharedHikeAddOutcome
import app.openhikes.core.model.SharedHikeCopies
import app.openhikes.core.model.SharedHikeLinkId
import app.openhikes.core.model.SharedHikeLoad
import app.openhikes.core.model.SharedHikePlace
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeSharedHikeLinkSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.SharedHikeFixtures
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.SharedHikeRoute
import com.google.common.truth.Truth.assertThat
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SharedHikeViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val id = SharedHikeFixtures.MADE_UP_ID
    private val walk: SharedHike = read(SharedHikeFixtures.THUMSEE_WALK)
    private val trail: SharedHike = read(SharedHikeFixtures.DRAWN_TRAIL)
    private val source = FakeSharedHikeLinkSource()
    private val repository = RecordingSharedHikeRepository(source)
    private val coordinator = MapClaimCoordinator()
    private val placesOverlay = TrailPlacesOverlayState()
    private val store = ViewModelStore()

    private fun TestScope.viewModel(
        linkId: String = id.value,
        settings: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        libraryStorage: LibraryStorage = LibraryStorage.Durable
    ): SharedHikeViewModel = SharedHikeViewModel(
        linkIdText = linkId,
        sharedHikeRepository = repository,
        userSettingsRepository = settings,
        mapClaimCoordinator = coordinator,
        trailPlacesOverlayState = placesOverlay,
        defaultDispatcher = StandardTestDispatcher(testScheduler),
        libraryStorage = libraryStorage
    ).also { store.put("shared-$linkId", it) }

    @Test
    fun showsTheSendersTitleDayAndFiguresAndDrawsTheLineWithoutSavingAnything() = runTest {
        source.answer(id, SharedHikeLoad.Loaded(walk))
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            val summary = checkNotNull(state.summary)
            assertThat(summary.title).isEqualTo("Thumsee Loop")
            assertThat(summary.day).isEqualTo(LocalDate.of(2026, 6, 12))
            assertThat(summary.distanceMeters).isEqualTo(5257.0)
            assertThat(summary.ascentMeters).isEqualTo(202.0)
            assertThat(summary.sharedBy).isEqualTo("Anna")
            assertThat(summary.notes).startsWith("Clear water")
            assertThat(state.savedCopyId).isNull()
            cancelAndIgnoreRemainingEvents()
        }

        assertThat(source.requests).containsExactly(id)
        assertThat(repository.added).isEmpty()
        val claim = checkNotNull(coordinator.activeClaim.value)
        assertThat(claim.routeKey).isEqualTo(SharedHikeRoute(id.value))
        assertThat(claim.selectedHikeId).isNull()
        val line = checkNotNull(claim.previewRoute)
        assertThat(line.tintHex).isEqualTo("#1B7F3B")
        // The walk's pause stays a break: two walked runs, never one line across it.
        assertThat(line.walkedSegments).hasSize(2)
        assertThat(coordinator.pendingCameraCommand.value).isInstanceOf(MapCameraCommand.FitBounds::class.java)
    }

    @Test
    fun aWalkShowsItsDurationAndItsPlacesInTheListAndOnTheMapWithoutSavingThem() = runTest {
        source.answer(id, SharedHikeLoad.Loaded(walk))
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            val summary = checkNotNull(expectMostRecentItem().summary)
            assertThat(summary.durationSeconds).isEqualTo(7800.0)
            assertThat(summary.estimatedSeconds).isNull()
            assertThat(summary.places.map { Triple(it.place.name, it.place.symbolKind, it.place.note) })
                .containsExactly(
                    Triple("Bench", TrailPlaceSymbol.VIEWPOINT, ""),
                    Triple("Parking by the Lake", TrailPlaceSymbol.PARKING, "Free before nine.")
                ).inOrder()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(pins().map { Triple(it.name, it.symbol, it.coordinate) }).containsExactly(
            Triple("Bench", TrailPlaceSymbol.VIEWPOINT, GeoCoordinate(47.7165, 12.8411)),
            Triple("Parking by the Lake", TrailPlaceSymbol.PARKING, GeoCoordinate(47.7165, 12.8661))
        ).inOrder()
        // There is no page of a place behind them until the hike is added.
        assertThat(placesOverlay.claimFor(SharedHikeRoute(id.value))?.overlay?.pinsAreButtons).isFalse()
        assertThat(repository.added).isEmpty()
    }

    @Test
    fun aTrailShowsTheTimeItIsEstimatedToTake() = runTest {
        source.answer(id, SharedHikeLoad.Loaded(trail))
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            val summary = checkNotNull(expectMostRecentItem().summary)
            assertThat(summary.durationSeconds).isNull()
            assertThat(summary.estimatedSeconds).isEqualTo(8580.0)
            assertThat(summary.places.map { it.place.name to it.place.symbolKind })
                .containsExactly("Kühroint" to TrailPlaceSymbol.SHELTER)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(pins().map { it.name }).containsExactly("Kühroint")
    }

    @Test
    fun aPlacesTextsCannotReorderTheScreenOrSpreadOverLines() = runTest {
        val hostile = SharedHikePlace(
            coordinate = GeoCoordinate(47.7165, 12.8411),
            name = "\u202EBench\n\n\nby the lake",
            kind = "no such kind",
            note = "Sunny\n\n\n\u2066all day."
        )
        val invisible = hostile.copy(name = "\u202E", kind = "WATER", note = "\u2067")
        source.answer(id, SharedHikeLoad.Loaded(walk.copy(places = listOf(hostile, invisible))))
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            val places = checkNotNull(expectMostRecentItem().summary).places.map { it.place }
            assertThat(places.map { it.name }).containsExactly("Bench by the lake", "").inOrder()
            assertThat(places.map { it.note }).containsExactly("Sunny all day.", "").inOrder()
            assertThat(places.map { it.symbolKind }).containsExactly(null, TrailPlaceSymbol.WATER).inOrder()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(pins().map { it.name }).containsExactly("Bench by the lake", "").inOrder()
    }

    @Test
    fun aLinkFullOfPlacesListsThemAllAndPinsAsManyAsTheMapMovesWith() = runTest {
        val many = List(SharedHikeDocument.MAXIMUM_PLACES) { index ->
            SharedHikePlace(GeoCoordinate(47.0 + index * 0.001, 12.8), "Place $index", "water", note = null)
        }
        source.answer(id, SharedHikeLoad.Loaded(walk.copy(places = many)))
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(checkNotNull(expectMostRecentItem().summary).places).hasSize(many.size)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(pins()).hasSize(100)
        assertThat(pins().map { it.id }.toSet()).hasSize(100)
        assertThat(pins().first().name).isEqualTo("Place 0")
        assertThat(pins().last().name).isEqualTo("Place 495")
    }

    @Test
    fun aPlaceTheMapCannotShowIsListedWithoutAPin() = runTest {
        val pole = SharedHikePlace(GeoCoordinate(90.0, 0.0), "North Pole", "summit", note = null)
        source.answer(id, SharedHikeLoad.Loaded(walk.copy(places = walk.places + pole)))
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(checkNotNull(expectMostRecentItem().summary).places.last().place.name).isEqualTo("North Pole")
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(pins().map { it.name }).containsExactly("Bench", "Parking by the Lake").inOrder()
    }

    @Test
    fun thePinsKeepToTheHikersPinsSwitch() = runTest {
        source.answer(id, SharedHikeLoad.Loaded(walk))
        val settings = FakeUserSettingsRepository(UserSettings(showsPlacePins = false))
        viewModel(settings = settings)
        advanceUntilIdle()
        assertThat(pins()).isEmpty()

        settings.setShowsPlacePins(true)
        advanceUntilIdle()
        assertThat(pins()).hasSize(2)
    }

    @Test
    fun aLaunchThatCouldNotOpenTheLibrarySaysSoBesideTheHike() = runTest {
        source.answer(id, SharedHikeLoad.Loaded(walk))
        val viewModel = viewModel(libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY })

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.summary?.title).isEqualTo("Thumsee Loop")
            assertThat(state.library).isEqualTo(LibraryStorageState.TEMPORARY)
            viewModel.onAddOrOpen()
            advanceUntilIdle()
            expectNoEvents()
        }
        assertThat(repository.added).isEmpty()

        // The hiker comes back after the page let go of what it reads.
        advanceTimeBy(COME_BACK_MILLIS)
        viewModel.uiState.test {
            advanceUntilIdle()
            val states = cancelAndConsumeRemainingEvents().filterIsInstance<Event.Item<SharedHikeUiState>>()
            assertThat(states.map { it.value.library }.toSet()).containsExactly(LibraryStorageState.TEMPORARY)
        }
    }

    @Test
    fun addingWaitsUntilTheLibraryIsKnownToBeOpen() = runTest {
        source.answer(id, SharedHikeLoad.Loaded(walk))
        val opening = CompletableDeferred<LibraryStorageState>()
        val viewModel = viewModel(libraryStorage = LibraryStorage { opening.await() })

        viewModel.uiState.test {
            advanceUntilIdle()
            val shown = expectMostRecentItem()
            assertThat(shown.summary?.title).isEqualTo("Thumsee Loop")
            assertThat(shown.library).isNull()
            viewModel.onAddOrOpen()
            advanceUntilIdle()
            expectNoEvents()
            assertThat(repository.added).isEmpty()

            opening.complete(LibraryStorageState.DURABLE)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().library).isEqualTo(LibraryStorageState.DURABLE)
            viewModel.onAddOrOpen()
            advanceUntilIdle()
            assertThat(repository.added).containsExactly(id)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anOrdinaryLaunchOffersAddingFromTheMomentTheHikeShows() = runTest {
        source.answer(id, SharedHikeLoad.Loaded(walk))
        val viewModel = viewModel()

        repeat(2) {
            viewModel.uiState.test {
                advanceUntilIdle()
                val states = cancelAndConsumeRemainingEvents().filterIsInstance<Event.Item<SharedHikeUiState>>()
                val shown = states.map { it.value }.filter { it.summary != null }
                assertThat(shown.map { it.library }.toSet()).containsExactly(LibraryStorageState.DURABLE)
            }
            advanceTimeBy(COME_BACK_MILLIS)
        }
    }

    @Test
    fun theSendersTextsCannotReorderTheScreenOrSpreadOverLines() = runTest {
        val hostile = walk.copy(
            title = "‮Thumsee\n\nLoop",
            sharedBy = "An⁦na\n\n\n",
            notes = "Clear water.\r\n‮Swim‬ at noon."
        )
        source.answer(id, SharedHikeLoad.Loaded(hostile))
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            val summary = checkNotNull(expectMostRecentItem().summary)
            assertThat(summary.title).isEqualTo("Thumsee Loop")
            assertThat(summary.sharedBy).isEqualTo("Anna")
            assertThat(summary.notes).isEqualTo("Clear water.\nSwim at noon.")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aTrailWithoutTimesShowsItsDistanceAndClimbInTheHikersUnits() = runTest {
        source.answer(id, SharedHikeLoad.Loaded(trail))
        val settings = FakeUserSettingsRepository(UserSettings(units = RegionalUnits(distance = DistanceUnit.IMPERIAL)))
        val viewModel = viewModel(settings = settings)

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
            assertThat(state.summary?.sharedBy).isNull()
            assertThat(state.summary?.notes).isNull()
            assertThat(state.summary?.ascentMeters).isEqualTo(817.0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun staysLoadingWhileTheSiteIsSlow() = runTest {
        val gate = CompletableDeferred<Unit>()
        source.gate = gate
        source.answer(id, SharedHikeLoad.Loaded(walk))
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().phase).isEqualTo(SharedHikePhase.Loading)
            assertThat(coordinator.activeClaim.value?.previewRoute).isNull()

            gate.complete(Unit)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().phase).isInstanceOf(SharedHikePhase.Loaded::class.java)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun everyFailureIsWordedAndOnlyThoseThatMayPassOfferTryAgain() = runTest {
        val expected = mapOf(
            SharedHikeLoad.Offline to SharedHikeProblem.OFFLINE,
            SharedHikeLoad.DataSaver to SharedHikeProblem.DATA_SAVER,
            SharedHikeLoad.NotFound to SharedHikeProblem.NOT_FOUND,
            SharedHikeLoad.NewerVersion to SharedHikeProblem.NEWER_VERSION,
            SharedHikeLoad.Unreadable to SharedHikeProblem.UNREADABLE,
            SharedHikeLoad.Unavailable to SharedHikeProblem.UNAVAILABLE
        )
        expected.forEach { (load, problem) ->
            val linkId = "Fail" + problem.ordinal.toString().padStart(18, '0')
            source.answer(checkNotNull(SharedHikeLinkId.parse(linkId)), load)
            val viewModel = viewModel(linkId = linkId)
            viewModel.uiState.test {
                advanceUntilIdle()
                assertThat(expectMostRecentItem().phase).isEqualTo(SharedHikePhase.Failed(problem))
                cancelAndIgnoreRemainingEvents()
            }
        }
        assertThat(SharedHikeProblem.entries.filter { it.canTryAgain })
            .containsExactly(SharedHikeProblem.OFFLINE, SharedHikeProblem.DATA_SAVER, SharedHikeProblem.UNAVAILABLE)
    }

    @Test
    fun tryAgainAsksOnceMoreOnlyAfterAnAnswerThatMayChange() = runTest {
        source.answer(id, SharedHikeLoad.Offline)
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().phase).isEqualTo(SharedHikePhase.Failed(SharedHikeProblem.OFFLINE))

            source.answer(id, SharedHikeLoad.Loaded(walk))
            viewModel.onTryAgain()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().summary?.title).isEqualTo("Thumsee Loop")

            // A loaded hike is not asked for again.
            viewModel.onTryAgain()
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(source.requests).containsExactly(id, id)
    }

    @Test
    fun aLinkThatIsGoneIsNotAskedForAgain() = runTest {
        source.answer(id, SharedHikeLoad.NotFound)
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            viewModel.onTryAgain()
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(source.requests).containsExactly(id)
    }

    @Test
    fun aKeyThatIsNoIdNeverReachesTheNetwork() = runTest {
        val viewModel = viewModel(linkId = "../api/hikes/x")

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().phase).isEqualTo(SharedHikePhase.Failed(SharedHikeProblem.NOT_FOUND))
            viewModel.onAddOrOpen()
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(source.requests).isEmpty()
        assertThat(repository.added).isEmpty()
    }

    @Test
    fun addingSavesOnceOnTheTapAndOpensTheCopy() = runTest {
        source.answer(id, SharedHikeLoad.Loaded(walk))
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(repository.added).isEmpty()

            viewModel.onAddOrOpen()
            viewModel.onAddOrOpen()
            advanceUntilIdle()
            val state = expectMostRecentItem()
            val copy = SharedHikeCopies.firstCopyId(id)
            assertThat(state.pendingOpenHikeId).isEqualTo(copy)
            assertThat(state.savedCopyId).isEqualTo(copy)
            assertThat(repository.added).containsExactly(id)

            viewModel.onConsumePendingOpenHike()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().pendingOpenHikeId).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aHikeAddedBeforeOpensItsCopyInsteadOfBeingAddedTwice() = runTest {
        val copy = SharedHikeCopies.firstCopyId(id)
        repository.savedCopies.value = mapOf(id to copy)
        source.answer(id, SharedHikeLoad.Offline)
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            // Offline, the copy is still there to open.
            assertThat(state.savedCopyId).isEqualTo(copy)

            viewModel.onAddOrOpen()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().pendingOpenHikeId).isEqualTo(copy)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(repository.added).isEmpty()
    }

    @Test
    fun aFailedAddSaysSoAndCanBeTriedAgain() = runTest {
        source.answer(id, SharedHikeLoad.Loaded(walk))
        repository.nextOutcome = SharedHikeAddOutcome.Failed
        val viewModel = viewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            viewModel.onAddOrOpen()
            advanceUntilIdle()
            val failed = expectMostRecentItem()
            assertThat(failed.addFailed).isTrue()
            assertThat(failed.isAdding).isFalse()
            assertThat(failed.pendingOpenHikeId).isNull()

            viewModel.onAddOrOpen()
            advanceUntilIdle()
            val added = expectMostRecentItem()
            assertThat(added.addFailed).isFalse()
            assertThat(added.pendingOpenHikeId).isEqualTo(SharedHikeCopies.firstCopyId(id))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun leavingTheScreenGivesTheMapBackToTheRecordingUnderneath() = runTest {
        coordinator.syncBackStack(listOf("home", RecordingRoute, SharedHikeRoute(id.value)))
        coordinator.registerClaim(MapClaim(routeKey = RecordingRoute, depth = 1))
        source.answer(id, SharedHikeLoad.Loaded(walk))
        viewModel()
        advanceUntilIdle()
        assertThat(coordinator.activeClaim.value?.routeKey).isEqualTo(SharedHikeRoute(id.value))
        assertThat(pins()).isNotEmpty()

        store.clear()
        advanceUntilIdle()

        assertThat(coordinator.activeClaim.value?.routeKey).isEqualTo(RecordingRoute)
        assertThat(coordinator.activeClaim.value?.previewRoute).isNull()
        assertThat(placesOverlay.claims.value).isEmpty()
    }

    private fun pins(): List<MapPlacePin> = placesOverlay.claimFor(SharedHikeRoute(id.value))?.overlay?.pins.orEmpty()

    private fun read(name: String): SharedHike =
        (SharedHikeDocument.read(SharedHikeFixtures.goldenText(name)) as SharedHikeDocumentRead.Read).hike

    private companion object {
        /** Longer than the page keeps reading for a hiker who left it. */
        const val COME_BACK_MILLIS = 6_000L
    }

    /**
     * The repository's two halves as the app's own: the seeded source for the document, and a
     * library of copies that only an add writes to.
     */
    private class RecordingSharedHikeRepository(private val source: FakeSharedHikeLinkSource) : SharedHikeRepository {
        val savedCopies = MutableStateFlow<Map<SharedHikeLinkId, HikeId>>(emptyMap())
        val added = mutableListOf<SharedHikeLinkId>()
        var nextOutcome: SharedHikeAddOutcome? = null

        override suspend fun load(id: SharedHikeLinkId): SharedHikeLoad = source.load(id)

        override fun observeSavedCopy(id: SharedHikeLinkId): Flow<HikeId?> = savedCopies.map { it[id] }

        override suspend fun addToMyHikes(
            id: SharedHikeLinkId,
            hike: SharedHike,
            asAnotherCopy: Boolean,
            zoneId: ZoneId
        ): SharedHikeAddOutcome {
            val forced = nextOutcome
            nextOutcome = null
            val existing = savedCopies.value[id]
            return when {
                forced != null -> forced
                existing != null -> SharedHikeAddOutcome.AlreadyInMyHikes(existing)
                else -> {
                    val copy = SharedHikeCopies.firstCopyId(id)
                    added += id
                    savedCopies.value = savedCopies.value + (id to copy)
                    SharedHikeAddOutcome.Added(copy)
                }
            }
        }
    }
}
