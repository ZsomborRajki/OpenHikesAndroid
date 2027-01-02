package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapFocusGate
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeListSort
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The order My Hikes shows: how it is sorted, and what moves made by hand build on. */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeLibraryOrderTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun theListIsSortedOffTheMainThreadAndFirstShownInItsOrder() = runTest {
        val settings = FakeUserSettingsRepository().apply { setHikeListSort(HikeListSort.ALPHABETICAL) }
        val held = ArrayDeque<Runnable>()
        val defaultDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                held += block
            }
        }
        val viewModel = createViewModel(FakeHikeRepository(fourHikes().reversed()), settings, defaultDispatcher)

        viewModel.uiState.test {
            advanceUntilIdle()
            // Nothing is sorted until the default dispatcher runs, and nothing unsorted stands in.
            assertThat(expectMostRecentItem().isLoaded).isFalse()

            while (held.isNotEmpty()) {
                held.removeFirst().run()
                advanceUntilIdle()
            }
            assertThat(awaitItem().hikes.map { it.id.value }).containsExactly("d", "c", "b", "a").inOrder()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aNewLanguageSortsTheNamesAgain() = runTest {
        val settings = FakeUserSettingsRepository().apply { setHikeListSort(HikeListSort.ALPHABETICAL) }
        val hikes = fourHikes().take(2).zip(listOf("Åre", "Zinkgruvan")) { hike, title -> hike.copy(title = title) }
        val viewModel = createViewModel(FakeHikeRepository(hikes), settings)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onLocaleShown(Locale.ENGLISH)
        advanceUntilIdle()
        assertThat(viewModel.shownIds()).containsExactly("a", "b").inOrder()

        viewModel.onLocaleShown(Locale.forLanguageTag("sv"))
        advanceUntilIdle()
        assertThat(viewModel.shownIds()).containsExactly("b", "a").inOrder()
    }

    @Test
    fun aMoveMadeWhileAnotherIsBeingSavedKeepsBoth() = runTest {
        val repo = FakeHikeRepository(fourHikes())
        val viewModel = createViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
        advanceUntilIdle()
        assertThat(viewModel.shownIds()).containsExactly("a", "b", "c", "d").inOrder()

        val gate = CompletableDeferred<Unit>()
        repo.saveOrderGate = gate
        viewModel.onEnterReorderMode()
        viewModel.onMoveHike(HikeId("b"), -1)
        advanceUntilIdle()
        viewModel.onMoveHike(HikeId("d"), -1)
        // Already first in the order asked for, though not yet in the one shown.
        viewModel.onMoveHike(HikeId("b"), -1)
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(viewModel.shownIds()).containsExactly("b", "a", "d", "c").inOrder()
    }

    @Test
    fun aMoveThatCouldNotBeSavedTakesTheMovesMadeOnItAlong() = runTest {
        val repo = FakeHikeRepository(fourHikes())
        val viewModel = createViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        repo.saveOrderGate = gate
        repo.nextOrderFailure = IOException("Disk locked")
        viewModel.onEnterReorderMode()
        viewModel.onMoveHike(HikeId("b"), -1)
        advanceUntilIdle()
        viewModel.onMoveHike(HikeId("d"), -1)
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.actionError).isEqualTo(HikeLibraryViewModel.SORT_ERROR_KEY)
        assertThat(viewModel.uiState.value.isCustomOrder).isFalse()
        assertThat(viewModel.shownIds()).containsExactly("a", "b", "c", "d").inOrder()

        // The next move starts from the order the list shows again.
        viewModel.onMoveHike(HikeId("d"), -1)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.actionError).isNull()
        assertThat(viewModel.shownIds()).containsExactly("a", "b", "d", "c").inOrder()
    }

    @Test
    fun movesKeepToTheirHikesWhileTheLibraryChangesAroundThem() = runTest {
        val repo = FakeHikeRepository(fourHikes())
        val viewModel = createViewModel(repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        repo.saveOrderGate = gate
        viewModel.onEnterReorderMode()
        viewModel.onMoveHike(HikeId("c"), -1)
        advanceUntilIdle()
        // Both come from another device while the move is being saved.
        repo.restoreHikeForTest(fourHikes().first().copy(id = HikeId("new"), dateEpochMillis = 50_000L))
        repo.deleteHike(HikeId("a"))
        advanceUntilIdle()
        viewModel.onMoveHike(HikeId("d"), -1)
        // Gone: nothing to move.
        viewModel.onMoveHike(HikeId("a"), 1)
        gate.complete(Unit)
        advanceUntilIdle()

        assertThat(viewModel.shownIds()).containsExactly("new", "c", "d", "b").inOrder()
    }

    private fun createViewModel(
        repo: FakeHikeRepository,
        settings: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        defaultDispatcher: CoroutineDispatcher = mainDispatcherRule.testDispatcher
    ): HikeLibraryViewModel = HikeLibraryViewModel(
        hikeRepository = repo,
        userSettingsRepository = settings,
        recordingController = FakeRecordingController(),
        trailWalkController = FakeTrailWalkController(),
        mapClaimCoordinator = MapClaimCoordinator(),
        routeHighlightState = RouteHighlightState(),
        mapFocusGate = MapFocusGate(),
        hikeLinks = FakeHikeLinkRepository(),
        importLandings = GpxImportLandings(),
        defaultDispatcher = defaultDispatcher,
        savedState = SavedStateHandle()
    )

    private fun HikeLibraryViewModel.shownIds(): List<String> = uiState.value.hikes.map { it.id.value }

    /** Newest first: a, b, c, d, which are the other way around by name. */
    private fun fourHikes(): List<Hike> =
        listOf("Zugspitze", "Watzmann", "Hochkalter", "Alpspitze").mapIndexed { index, title ->
            Hike(
                id = HikeId(('a' + index).toString()),
                title = title,
                distanceMeters = 1_000.0,
                dateEpochMillis = 40_000L - index
            )
        }
}
