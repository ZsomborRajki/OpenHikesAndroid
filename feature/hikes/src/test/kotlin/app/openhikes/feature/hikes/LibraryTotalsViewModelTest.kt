package app.openhikes.feature.hikes

import app.cash.turbine.test
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryTotalsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun aLibraryThatCouldNotBeOpenedHasNoTotalsRatherThanNone() = runTest {
        val viewModel = LibraryTotalsViewModel(
            hikeRepository = FakeHikeRepository(),
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = TestClock(Instant.parse("2026-06-15T12:00:00Z")),
            zoneIdProvider = { ZoneOffset.UTC },
            libraryStorage = LibraryStorage { LibraryStorageState.TEMPORARY }
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().loadState).isEqualTo(LibraryTotalsLoadState.Unavailable)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun computesTotalsReflectsUnitChangesAndGuardsDeletedRecordOpens() = runTest {
        val t0 = Instant.parse("2026-05-10T08:00:00Z").toEpochMilli()
        val hike = Hike(
            id = HikeId("h-timed"),
            title = "Spring Crest",
            distanceMeters = 6_400.0,
            dateEpochMillis = t0,
            route = listOf(
                RouteCoordinate(47.70, 12.80, elevationMeters = 600.0, timestampEpochMillis = t0),
                RouteCoordinate(47.72, 12.82, elevationMeters = 950.0, timestampEpochMillis = t0 + 3_600_000L)
            )
        )
        val repo = FakeHikeRepository(listOf(hike))
        val settingsRepo = FakeUserSettingsRepository()
        val clock = TestClock(Instant.parse("2026-06-15T12:00:00Z"))
        val viewModel = LibraryTotalsViewModel(
            hikeRepository = repo,
            userSettingsRepository = settingsRepo,
            clock = clock,
            zoneIdProvider = { ZoneOffset.UTC }
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            val state = loaded.loadState as LibraryTotalsLoadState.Loaded
            assertThat(state.totals.year).isEqualTo(2026)
            assertThat(state.totals.thisYear.distanceMeters).isWithin(0.1).of(6_400.0)
            assertThat(state.totals.longest?.hikeId).isEqualTo(hike.id)
            assertThat(loaded.distanceUnit).isEqualTo(DistanceUnit.METRIC)

            settingsRepo.changeRegionalUnits(RegionalUnits(distance = DistanceUnit.IMPERIAL))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)

            val opened = mutableListOf<HikeId>()
            viewModel.onOpenRecordHike(hike.id) { opened.add(it) }
            advanceUntilIdle()
            assertThat(opened).containsExactly(hike.id)

            repo.deleteHike(hike.id)
            advanceUntilIdle()
            val afterDelete = expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded
            assertThat(afterDelete.totals.thisYear.outings).isEqualTo(0)
            assertThat(afterDelete.totals.longest).isNull()

            viewModel.onOpenRecordHike(hike.id) { opened.add(it) }
            advanceUntilIdle()
            assertThat(opened).containsExactly(hike.id)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun surfacesStorageFailureAndRecoversOnRetry() = runTest {
        val repo = FakeHikeRepository().apply {
            nextTotalsFailure = IOException("Disk unavailable")
        }
        val viewModel = LibraryTotalsViewModel(
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = TestClock(Instant.parse("2026-06-15T12:00:00Z")),
            zoneIdProvider = { ZoneOffset.UTC }
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().loadState).isEqualTo(LibraryTotalsLoadState.Error)

            viewModel.onRetry()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().loadState).isInstanceOf(LibraryTotalsLoadState.Loaded::class.java)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun refreshesTotalsWhenTrimmingLeadingPauseMovesStartAcrossNewYear() = runTest {
        val late2025 = Instant.parse("2025-12-31T23:55:00Z").toEpochMilli()
        val early2026 = Instant.parse("2026-01-01T00:05:00Z").toEpochMilli()
        val end2026 = Instant.parse("2026-01-01T01:05:00Z").toEpochMilli()
        val fullRoute = listOf(
            RouteCoordinate(47.70, 12.80, elevationMeters = 600.0, timestampEpochMillis = late2025),
            RouteCoordinate(
                47.70,
                12.80,
                elevationMeters = 600.0,
                timestampEpochMillis = early2026,
                boundary = RouteBoundary.PAUSED
            ),
            RouteCoordinate(47.72, 12.82, elevationMeters = 900.0, timestampEpochMillis = end2026)
        )
        val profile = RouteProfile.from(fullRoute)
        val distanceMeters = profile.totalDistanceMeters
        val hike = Hike(
            id = HikeId("h-new-year"),
            title = "Midnight Climb",
            distanceMeters = distanceMeters,
            dateEpochMillis = late2025,
            route = fullRoute
        )
        val repo = FakeHikeRepository(listOf(hike))
        val viewModel = LibraryTotalsViewModel(
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = TestClock(Instant.parse("2026-06-15T12:00:00Z")),
            zoneIdProvider = { ZoneOffset.UTC }
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val beforeTrim = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(beforeTrim.lastYear.outings).isEqualTo(1)
            assertThat(beforeTrim.thisYear.outings).isEqualTo(0)

            // Trimming the leading pause preserves distance, climb, and walk count
            // while shifting the recorded start date into 2026.
            val edited = EditedLine.build(
                whole = fullRoute,
                distances = profile.distances,
                cuts = EditedLine.Cuts(range = 0.0..distanceMeters, takingOff = RouteTrim.EndPauses.START),
                replacing = fullRoute
            )!!
            repo.applyRouteEdit(
                hikeId = hike.id,
                expectedCurrentRoute = fullRoute,
                edited = edited
            )
            advanceUntilIdle()
            val afterTrim = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(afterTrim.lastYear.outings).isEqualTo(0)
            assertThat(afterTrim.thisYear.outings).isEqualTo(1)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun countsAFutureTrackOnceWhenShownAgainAfterItBeginsAndKeepsItInTheLibrary() = runTest {
        val savedOn = Instant.parse("2026-03-10T09:00:00Z").toEpochMilli()
        val firstStamp = Instant.parse("2026-03-12T08:00:00Z").toEpochMilli()
        val hike = Hike(
            id = HikeId("h-ahead"),
            title = "Stamped Ahead",
            distanceMeters = 20_000.0,
            dateEpochMillis = savedOn,
            route = listOf(
                RouteCoordinate(47.70, 12.80, elevationMeters = 600.0, timestampEpochMillis = firstStamp),
                RouteCoordinate(47.72, 12.82, elevationMeters = 950.0, timestampEpochMillis = firstStamp + 3_600_000L)
            )
        )
        val repo = FakeHikeRepository(listOf(hike))
        val clock = TestClock(Instant.parse("2026-03-10T12:00:00Z"))
        val viewModel = LibraryTotalsViewModel(
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = clock,
            zoneIdProvider = { ZoneOffset.UTC }
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val ahead = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(ahead.allTime.outings).isEqualTo(0)
            assertThat(ahead.longest).isNull()
            assertThat(ahead.refreshAtEpochMillis).isEqualTo(firstStamp)
            cancelAndIgnoreRemainingEvents()
        }
        advanceTimeBy(STOP_TIMEOUT_MILLIS + 1)

        // Shown again before the track begins: still not counted.
        clock.set(Instant.ofEpochMilli(firstStamp - 1))
        viewModel.uiState.test {
            advanceUntilIdle()
            val stillAhead = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(stillAhead.allTime.outings).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
        advanceTimeBy(STOP_TIMEOUT_MILLIS + 1)

        clock.set(Instant.parse("2026-03-12T10:00:00Z"))
        viewModel.uiState.test {
            advanceUntilIdle()
            val walked = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(walked.thisYear.outings).isEqualTo(1)
            assertThat(walked.allTime.outings).isEqualTo(1)
            assertThat(walked.allTime.distanceMeters).isWithin(0.1).of(20_000.0)
            assertThat(walked.monthsThisYear[2].distanceMeters).isWithin(0.1).of(20_000.0)
            assertThat(walked.longest?.hikeId).isEqualTo(hike.id)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(repo.observeHike(hike.id).first()?.dateEpochMillis).isEqualTo(savedOn)
    }

    @Test
    fun sumsAgainInTheNewZoneWhenShownAfterTheHikerCrossesIntoAnotherYear() = runTest {
        val start = Instant.parse("2026-12-31T11:30:00Z").toEpochMilli()
        val hike = Hike(
            id = HikeId("h-eve"),
            title = "Year's End",
            distanceMeters = 5_000.0,
            dateEpochMillis = start,
            route = listOf(
                RouteCoordinate(47.70, 12.80, elevationMeters = 600.0, timestampEpochMillis = start),
                RouteCoordinate(47.72, 12.82, elevationMeters = 950.0, timestampEpochMillis = start + 1_800_000L)
            )
        )
        var zone: ZoneId = ZoneOffset.UTC
        val viewModel = LibraryTotalsViewModel(
            hikeRepository = FakeHikeRepository(listOf(hike)),
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = TestClock(Instant.parse("2026-12-31T12:00:00Z")),
            zoneIdProvider = { zone }
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val inUtc = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(inUtc.year).isEqualTo(2026)
            assertThat(inUtc.monthsThisYear[11].distanceMeters).isWithin(0.1).of(5_000.0)
            cancelAndIgnoreRemainingEvents()
        }
        advanceTimeBy(STOP_TIMEOUT_MILLIS + 1)

        // Same moment, but Auckland is already in 2027 and the hike began there after midnight.
        zone = ZoneId.of("Pacific/Auckland")
        viewModel.uiState.test {
            advanceUntilIdle()
            val inAuckland = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(inAuckland.year).isEqualTo(2027)
            assertThat(inAuckland.thisYear.outings).isEqualTo(1)
            assertThat(inAuckland.lastYear.outings).isEqualTo(0)
            assertThat(inAuckland.monthsThisYear[0].distanceMeters).isWithin(0.1).of(5_000.0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun sumsAgainWhenShownAfterTheClockIsSetBackBeforeTheFiguresMoment() = runTest {
        val start = Instant.parse("2026-05-10T08:00:00Z").toEpochMilli()
        val hike = Hike(
            id = HikeId("h-may"),
            title = "May Ridge",
            distanceMeters = 7_000.0,
            dateEpochMillis = start,
            route = listOf(
                RouteCoordinate(47.70, 12.80, elevationMeters = 600.0, timestampEpochMillis = start),
                RouteCoordinate(47.72, 12.82, elevationMeters = 950.0, timestampEpochMillis = start + 3_600_000L)
            )
        )
        val clock = TestClock(Instant.parse("2026-05-20T12:00:00Z"))
        val viewModel = LibraryTotalsViewModel(
            hikeRepository = FakeHikeRepository(listOf(hike)),
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = clock,
            zoneIdProvider = { ZoneOffset.UTC }
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val inMay = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(inMay.thisYear.outings).isEqualTo(1)
            assertThat(inMay.hasBegun(inMay.monthsThisYear[4])).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
        advanceTimeBy(STOP_TIMEOUT_MILLIS + 1)

        // The device clock is set back to March: May has not begun, and its hike is not walked yet.
        clock.set(Instant.parse("2026-03-05T12:00:00Z"))
        viewModel.uiState.test {
            advanceUntilIdle()
            val inMarch = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(inMarch.thisYear.outings).isEqualTo(0)
            assertThat(inMarch.hasBegun(inMarch.monthsThisYear[4])).isFalse()
            assertThat(inMarch.refreshAtEpochMillis).isEqualTo(Instant.parse("2026-04-01T00:00:00Z").toEpochMilli())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun reachesLastYearsOutingByThisDayWhileTheScreenStaysShown() = runTest {
        val lastYearStart = Instant.parse("2025-03-11T09:00:00Z").toEpochMilli()
        val hike = Hike(
            id = HikeId("h-last-march"),
            title = "Last March",
            distanceMeters = 9_000.0,
            dateEpochMillis = lastYearStart,
            route = listOf(
                RouteCoordinate(47.70, 12.80, elevationMeters = 600.0, timestampEpochMillis = lastYearStart),
                RouteCoordinate(
                    47.72,
                    12.82,
                    elevationMeters = 950.0,
                    timestampEpochMillis = lastYearStart + 3_600_000L
                )
            )
        )
        val clock = TestClock(Instant.parse("2026-03-10T12:00:00Z"))
        val viewModel = LibraryTotalsViewModel(
            hikeRepository = FakeHikeRepository(listOf(hike)),
            userSettingsRepository = FakeUserSettingsRepository(),
            clock = clock,
            zoneIdProvider = { ZoneOffset.UTC }
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val before = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(before.lastYearByNow.outings).isEqualTo(0)
            assertThat(before.refreshAtEpochMillis).isEqualTo(Instant.parse("2026-03-11T09:00:00Z").toEpochMilli())

            // A minute's tick before that moment sums nothing again.
            clock.set(Instant.parse("2026-03-11T08:59:00Z"))
            viewModel.onTimeChanged()
            advanceUntilIdle()
            expectNoEvents()

            clock.set(Instant.parse("2026-03-11T09:00:00Z"))
            viewModel.onTimeChanged()
            advanceUntilIdle()
            val after = (expectMostRecentItem().loadState as LibraryTotalsLoadState.Loaded).totals
            assertThat(after.lastYearByNow.distanceMeters).isWithin(0.1).of(9_000.0)
            assertThat(after.lastYear.outings).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
