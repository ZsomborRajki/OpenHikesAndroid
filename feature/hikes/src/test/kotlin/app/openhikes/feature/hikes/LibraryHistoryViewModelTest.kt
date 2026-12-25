package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.Event
import app.cash.turbine.test
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryHistoryViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val clock = TestClock(Instant.parse("2026-06-15T12:00:00Z"))
    private var zone: ZoneId = ZoneOffset.UTC

    @Test
    fun readsNothingUntilTheSwitchIsOnThenListsWhatTotalsCountsByMonth() = runTest {
        val repo = FakeHikeRepository(listOf(timedHike(), ridge()))
        repo.seedWalkForTest(walk("walk-may", startedAt = "2026-05-20T09:00:00Z"))
        val viewModel = viewModel(repo)

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isShown).isFalse()
            assertThat(repo.historyReadCount).isEqualTo(0)

            viewModel.onToggle()
            advanceUntilIdle()
            val shown = expectMostRecentItem()
            assertThat(shown.isShown).isTrue()
            val months = (shown.content as LibraryHistoryContent.Read).months
            assertThat(
                months.map {
                    it.yearMonth
                }
            ).containsExactly(YearMonth.of(2026, 6), YearMonth.of(2026, 5)).inOrder()
            val june = months.first().rows.single()
            assertThat(june.key).isEqualTo("hike:timed")
            assertThat(june.walkId).isNull()
            assertThat(june.figures.seconds).isEqualTo(3_600.0)
            val may = months.last().rows.single()
            assertThat(may.key).isEqualTo("walk:walk-may")
            assertThat(may.walkId).isEqualTo("walk-may")
            assertThat(may.hike.displayTitle).isEqualTo("Ridge")
            assertThat(may.figures.coveredPercent).isEqualTo(50)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun theSwitchIsKeptInTheScreensSavedStateAndStartsOff() = runTest {
        val repo = FakeHikeRepository(listOf(timedHike()))
        val savedState = SavedStateHandle()
        val first = viewModel(repo, savedState)
        assertThat(first.uiState.value.isShown).isFalse()

        first.onToggle()
        // The system ended the app in the background: the screen's saved state comes back.
        val restored = viewModel(repo, savedState)

        restored.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.isShown).isTrue()
            assertThat(state.content).isInstanceOf(LibraryHistoryContent.Read::class.java)

            restored.onToggle()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isShown).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(viewModel(repo, savedState).uiState.value.isShown).isFalse()
    }

    @Test
    fun aRenameShowsAndADeletedHikeTakesItsRowsWithIt() = runTest {
        val repo = FakeHikeRepository(listOf(timedHike(), ridge()))
        repo.seedWalkForTest(walk("walk-may", startedAt = "2026-05-20T09:00:00Z"))
        repo.seedWalkForTest(walk("walk-june", startedAt = "2026-06-02T09:00:00Z"))
        val viewModel = viewModel(repo)
        viewModel.onToggle()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(rowKeys(expectMostRecentItem()))
                .containsExactly("hike:timed", "walk:walk-june", "walk:walk-may")
                .inOrder()

            repo.renameHike(RIDGE, "Ridge Loop")
            advanceUntilIdle()
            val renamed = (expectMostRecentItem().content as LibraryHistoryContent.Read).months
            assertThat(renamed.flatMap { it.rows }.filter { it.hike.id == RIDGE }.map { it.hike.displayTitle })
                .containsExactly("Ridge Loop", "Ridge Loop")

            repo.deleteHike(RIDGE)
            advanceUntilIdle()
            val afterDelete = expectMostRecentItem()
            assertThat(rowKeys(afterDelete)).containsExactly("hike:timed")
            assertThat((afterDelete.content as LibraryHistoryContent.Read).months.map { it.key })
                .containsExactly("month:2026-06")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anEmptyLibraryReadsAsNoMonths() = runTest {
        val viewModel = viewModel(FakeHikeRepository(listOf(ridge())))
        viewModel.onToggle()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().content).isEqualTo(LibraryHistoryContent.Read(emptyList()))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aFailedReadSaysSoAndTryAgainReadsAgain() = runTest {
        val repo = FakeHikeRepository(listOf(timedHike())).apply {
            nextHistoryFailure = IOException("Disk unavailable")
        }
        val viewModel = viewModel(repo)
        viewModel.onToggle()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().content).isEqualTo(LibraryHistoryContent.Failed)

            viewModel.onRetry()
            advanceUntilIdle()
            assertThat(rowKeys(expectMostRecentItem())).containsExactly("hike:timed")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun nothingIsReadWhileOffAndTurningItBackOnReadsAgainWithoutALoadingState() = runTest {
        val repo = FakeHikeRepository(listOf(timedHike(), timedHike(id = "april", start = "2026-04-02T08:00:00Z")))
        val viewModel = viewModel(repo)
        viewModel.onToggle()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(rowKeys(expectMostRecentItem())).containsExactly("hike:timed", "hike:april").inOrder()
            viewModel.onToggle()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isShown).isFalse()
            val readsWhenTurnedOff = repo.historyReadCount

            repo.deleteHike(HikeId("april"))
            advanceUntilIdle()
            assertThat(repo.historyReadCount).isEqualTo(readsWhenTurnedOff)

            viewModel.onToggle()
            advanceUntilIdle()
            val shownAgain = cancelAndConsumeRemainingEvents()
                .filterIsInstance<Event.Item<LibraryHistoryUiState>>()
                .map { it.value }
            assertThat(shownAgain.map { it.content }).doesNotContain(LibraryHistoryContent.Loading)
            assertThat(rowKeys(shownAgain.last())).containsExactly("hike:timed")
            assertThat(repo.historyReadCount).isEqualTo(readsWhenTurnedOff + 1)
        }
    }

    @Test
    fun readsAgainOnlyOnceAnOutingAheadBeginsTheClockGoesBackOrTheZoneMoves() = runTest {
        val ahead = timedHike(id = "ahead", start = "2026-06-20T08:00:00Z")
        val repo = FakeHikeRepository(listOf(timedHike(), ahead))
        val viewModel = viewModel(repo)
        viewModel.onToggle()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(rowKeys(expectMostRecentItem())).containsExactly("hike:timed")
            val reads = repo.historyReadCount

            clock.advanceBy(Duration.ofDays(1))
            viewModel.onTimeChanged()
            advanceUntilIdle()
            assertThat(repo.historyReadCount).isEqualTo(reads)

            clock.set(Instant.parse("2026-06-20T08:30:00Z"))
            viewModel.onTimeChanged()
            advanceUntilIdle()
            assertThat(repo.historyReadCount).isEqualTo(reads + 1)
            assertThat(rowKeys(expectMostRecentItem())).containsExactly("hike:ahead", "hike:timed").inOrder()

            clock.set(Instant.parse("2026-06-19T08:30:00Z"))
            viewModel.onTimeChanged()
            advanceUntilIdle()
            assertThat(repo.historyReadCount).isEqualTo(reads + 2)
            assertThat(rowKeys(expectMostRecentItem())).containsExactly("hike:timed")

            zone = ZoneId.of("Pacific/Auckland")
            viewModel.onTimeChanged()
            advanceUntilIdle()
            assertThat(repo.historyReadCount).isEqualTo(reads + 3)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun comingBackTurningItBackOnARenameOrAutoFollowReadNothingAndANewWalkReadsAgain() = runTest {
        val repo = FakeHikeRepository(listOf(timedHike(), ridge()))
        repo.seedWalkForTest(walk("walk-may", startedAt = "2026-05-20T09:00:00Z"))
        val viewModel = viewModel(repo)
        viewModel.onToggle()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(rowKeys(expectMostRecentItem())).containsExactly("hike:timed", "walk:walk-may").inOrder()
            cancelAndIgnoreRemainingEvents()
        }
        val reads = repo.historyReadCount
        assertThat(reads).isEqualTo(1)

        // Away for longer than the list stays collected, then back: the same library, no read.
        advanceTimeBy(Duration.ofMinutes(1).toMillis())
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(rowKeys(expectMostRecentItem())).containsExactly("hike:timed", "walk:walk-may").inOrder()

            viewModel.onToggle()
            advanceUntilIdle()
            viewModel.onToggle()
            advanceUntilIdle()
            assertThat(repo.historyReadCount).isEqualTo(reads)

            repo.renameHike(RIDGE, "Ridge Loop")
            repo.setAutoFollowEnabled(RIDGE, enabled = false)
            advanceUntilIdle()
            assertThat(repo.historyReadCount).isEqualTo(reads)
            val renamed = (expectMostRecentItem().content as LibraryHistoryContent.Read).months
            assertThat(renamed.flatMap { it.rows }.single { it.hike.id == RIDGE }.hike.displayTitle)
                .isEqualTo("Ridge Loop")

            repo.seedWalkForTest(walk("walk-june", startedAt = "2026-06-02T09:00:00Z"))
            advanceUntilIdle()
            assertThat(repo.historyReadCount).isEqualTo(reads + 1)
            assertThat(rowKeys(expectMostRecentItem()))
                .containsExactly("hike:timed", "walk:walk-june", "walk:walk-may")
                .inOrder()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun theSwitchShowsTheTapAtOnceWithTheListLastDrawnBeforeTheHikesAnswer() = runTest {
        val fake = FakeHikeRepository(listOf(timedHike()))
        val hikesAnswer = MutableStateFlow(true)
        // The store's hikes are a fresh query on each collection, answered when Room gets to it.
        val repo = object : HikeRepository by fake {
            override val hikes: Flow<List<HikeSummary>> = flow {
                hikesAnswer.first { it }
                emitAll(fake.hikes)
            }
        }
        val viewModel = LibraryHistoryViewModel(
            hikeRepository = repo,
            clock = clock,
            zoneIdProvider = { zone },
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            savedState = SavedStateHandle()
        )

        viewModel.uiState.test {
            hikesAnswer.value = false
            viewModel.onToggle()
            advanceUntilIdle()
            // On at once, with nothing drawn yet to show.
            expectMostRecentItem().let { first ->
                assertThat(first.isShown).isTrue()
                assertThat(first.content).isEqualTo(LibraryHistoryContent.Loading)
            }

            hikesAnswer.value = true
            advanceUntilIdle()
            assertThat(rowKeys(expectMostRecentItem())).containsExactly("hike:timed")

            viewModel.onToggle()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isShown).isFalse()

            hikesAnswer.value = false
            viewModel.onToggle()
            advanceUntilIdle()
            val again = expectMostRecentItem()
            assertThat(again.isShown).isTrue()
            assertThat(rowKeys(again)).containsExactly("hike:timed")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aLibraryThatCouldNotBeOpenedIsNotAnEmptyHistory() = runTest {
        val viewModel = viewModel(
            repo = FakeHikeRepository(),
            libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
        )
        viewModel.onToggle()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().content).isEqualTo(LibraryHistoryContent.Unavailable)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun viewModel(
        repo: FakeHikeRepository,
        savedState: SavedStateHandle = SavedStateHandle(),
        libraryStorage: LibraryStorage = LibraryStorage.Durable
    ) = LibraryHistoryViewModel(
        hikeRepository = repo,
        clock = clock,
        zoneIdProvider = { zone },
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        savedState = savedState,
        libraryStorage = libraryStorage
    )

    private fun rowKeys(state: LibraryHistoryUiState): List<String> =
        (state.content as LibraryHistoryContent.Read).months.flatMap { month -> month.rows.map { it.key } }

    private fun timedHike(id: String = "timed", start: String = "2026-06-10T08:00:00Z"): Hike {
        val t0 = Instant.parse(start).toEpochMilli()
        return Hike(
            id = HikeId(id),
            title = "Spring Crest",
            distanceMeters = 6_400.0,
            dateEpochMillis = t0,
            route = listOf(
                RouteCoordinate(47.70, 12.80, elevationMeters = 600.0, timestampEpochMillis = t0),
                RouteCoordinate(47.72, 12.82, elevationMeters = 950.0, timestampEpochMillis = t0 + 3_600_000L)
            )
        )
    }

    /** A drawn trail with no times, which counts only by its walks. */
    private fun ridge(): Hike = Hike(
        id = RIDGE,
        title = "Ridge",
        distanceMeters = RIDGE_LENGTH,
        dateEpochMillis = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli(),
        route = RIDGE_ROUTE
    )

    private fun walk(id: String, startedAt: String): HikeWalk {
        val start = Instant.parse(startedAt).toEpochMilli()
        return HikeWalk(
            id = id,
            hikeId = RIDGE,
            startedAtEpochMillis = start,
            endedAtEpochMillis = start + 7_200_000L,
            distanceMeters = RIDGE_LENGTH / 2,
            durationSeconds = 5_400.0,
            coveredIntervals = listOf(0.0, RIDGE_LENGTH / 2),
            furthestDistanceMeters = RIDGE_LENGTH / 2,
            routeDistanceMeters = RIDGE_LENGTH,
            routeRevision = TrailWalkRecord.routeRevision(RIDGE_ROUTE)
        )
    }

    private companion object {
        val RIDGE = HikeId("ridge")
        val RIDGE_ROUTE = listOf(
            RouteCoordinate(46.50, 11.30, elevationMeters = 1_200.0),
            RouteCoordinate(46.51, 11.30, elevationMeters = 1_350.0),
            RouteCoordinate(46.52, 11.30, elevationMeters = 1_500.0)
        )
        val RIDGE_LENGTH = RouteGeometry.routeLengthMeters(RIDGE_ROUTE)
    }
}
