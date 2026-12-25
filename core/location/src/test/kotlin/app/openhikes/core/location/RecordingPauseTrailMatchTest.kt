package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphCorridor
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailGraphRegion
import app.openhikes.core.model.TrailGraphSquareGrid
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@Suppress("TooManyFunctions")
class RecordingPauseTrailMatchTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun twoLegPausedWalkConsultsOnlyWalkedSquaresMatchesBothLegsAndPreservesPauseBreak() = runTest {
        val westSquare = TrailGraphSquareGrid.regionContaining(WEST_COORDS.first())
        val eastSquare = TrailGraphSquareGrid.regionContaining(EAST_COORDS.first())
        assertThat(eastSquare.x - westSquare.x).isGreaterThan(TrailGraphProvider.MAX_NETWORK_REGIONS)
        val provider = twoLegCachedProvider(westSquare, eastSquare)
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), provider)
        try {
            harness.controller.start()
            emitWalk(harness, WEST_COORDS)
            assertThat(harness.controller.stats.value.currentTrail?.name).isEqualTo("West Path")
            assertThat(provider.cachedRegionsConsulted.toSet()).containsExactly(westSquare)

            harness.controller.pause()
            harness.clock.advanceBy(Duration.ofMinutes(45))
            harness.controller.resume()
            provider.cachedRegionsConsulted.clear()

            harness.locationFeed.emitFix(fixAt(EAST_COORDS[0], harness.clock))
            assertThat(harness.controller.stats.value.currentTrail).isNull()
            // The lone first fix after the resume still reads its own square, never the transfer.
            assertThat(provider.cachedRegionsConsulted.toSet()).containsExactly(westSquare, eastSquare)
            provider.cachedRegionsConsulted.clear()

            harness.clock.advanceBy(Duration.ofSeconds(10))
            emitWalk(harness, EAST_COORDS.drop(1))
            assertThat(harness.controller.stats.value.currentTrail?.name).isEqualTo("East Path")
            // The live window's last fix before the pause stays a one-fix run in its own square.
            assertThat(provider.cachedRegionsConsulted.toSet()).containsExactly(westSquare, eastSquare)
            assertThat(provider.cachedRegionsConsulted.none { it.x in (westSquare.x + 1) until eastSquare.x })
                .isTrue()

            provider.cachedRegionsConsulted.clear()
            val stopPrefetchBefore = provider.prefetchRegionsAsked.count { !it.second }
            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()

            assertThat(provider.cachedRegionsConsulted).containsExactly(westSquare, eastSquare).inOrder()
            assertThat(provider.prefetchRegionsAsked.drop(stopPrefetchBefore).count { !it.second }).isEqualTo(0)
            assertThat(
                provider.fetchedRegions.any { it.first.x in (westSquare.x + 2) until (eastSquare.x - 1) }
            ).isFalse()

            val prepared = requireNotNull(harness.hikeRepository.lastFinalizedPrepared)
            assertThat(prepared.matchResult?.matchedLegCount).isEqualTo(4)
            assertThat(prepared.distanceMeters).isLessThan(300.0)
            assertThat(saved.route[3].boundary).isEqualTo(RouteBoundary.PAUSED)
            assertThat(prepared.rawRoute[3].boundary).isEqualTo(RouteBoundary.PAUSED)
            assertThat(prepared.rawRoute.map { it.coordinate }).isEqualTo(WEST_COORDS + EAST_COORDS)
            assertThat(saved.route.subList(0, 3).all { abs(it.longitude - 12.0101) < 1e-5 }).isTrue()
            assertThat(saved.route.subList(3, 6).all { abs(it.longitude - 15.0101) < 1e-5 }).isTrue()
            assertThat(saved.routeEdit?.assembly?.checks?.map { it.kind }).containsExactly(
                RouteCheck.Kind.SNAPPED,
                RouteCheck.Kind.SNAPPED
            )
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun twoSparseGapsSeparatedByPauseFetchAndConsultOnlyGapSquaresWithoutBridgingTransfer() = runTest {
        val westGap = GeoCoordinate(47.0250, 12.0100) to GeoCoordinate(47.0450, 12.0100)
        val eastGap = GeoCoordinate(47.0250, 15.0100) to GeoCoordinate(47.0450, 15.0100)
        val westSquares = TrailGraphCorridor.regionsAlong(TrailLegEnds(westGap.first, westGap.second))
        val eastSquares = TrailGraphCorridor.regionsAlong(TrailLegEnds(eastGap.first, eastGap.second))
        val westGraph = bentTrailGraph(30L, "West Gap", westGap.first, GeoCoordinate(47.0350, 12.0120), westGap.second)
        val eastGraph = bentTrailGraph(40L, "East Gap", eastGap.first, GeoCoordinate(47.0350, 15.0120), eastGap.second)
        val provider = SquareFakeTrailGraphProvider(
            remoteByRegion = (westSquares.map { it to westGraph } + eastSquares.map { it to eastGraph }).toMap(),
            allowSpeculativePrefetch = false,
            allowInteractivePrefetch = true
        )
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), provider)
        try {
            emitTwoGapsWithPause(harness, westGap, eastGap, Duration.ofMinutes(35))
            provider.cachedRegionsConsulted.clear()
            provider.fetchedRegions.clear()
            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()

            val expectedSquares = westSquares + eastSquares
            assertThat(provider.fetchedRegions.filter { !it.second }.map { it.first })
                .containsExactlyElementsIn(expectedSquares)
                .inOrder()
            assertThat(provider.cachedRegionsConsulted).containsExactlyElementsIn(expectedSquares).inOrder()
            assertThat(provider.cachedRegionsConsulted.any { it.x in (westSquares[0].x + 1) until eastSquares[0].x })
                .isFalse()
            assertThat(
                provider.prefetchRegionsAsked
                    .filter { !it.second }
                    .any { it.first.x in (westSquares[0].x + 1) until eastSquares[0].x }
            ).isFalse()

            val prepared = requireNotNull(harness.hikeRepository.lastFinalizedPrepared)
            assertThat(prepared.matchResult?.legs?.map { it.isBridged }).containsExactly(true, false, true).inOrder()
            assertThat(saved.route.any { abs(it.longitude - 12.0120) < 1e-4 }).isTrue()
            assertThat(saved.route.any { abs(it.longitude - 15.0120) < 1e-4 }).isTrue()
            assertThat(saved.route.count { it.boundary == RouteBoundary.PAUSED }).isEqualTo(1)
            assertThat(prepared.rawRoute[2].boundary).isEqualTo(RouteBoundary.PAUSED)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun shortDiagonalCornerGapAndSecondSparseGapFetchIntermediateTileWithoutBridgingPause() = runTest {
        val nw = TrailGraphRegion(zoom = 12, x = 2047, y = 2047)
        val sw = TrailGraphRegion(zoom = 12, x = 2047, y = 2048)
        val se = TrailGraphRegion(zoom = 12, x = 2048, y = 2048)
        val cornerGap = GeoCoordinate(0.003, -0.007) to GeoCoordinate(-0.004, 0.003)
        val cornerBend = GeoCoordinate(-0.001, -0.004)
        val cornerGraph = bentTrailGraph(50L, "Corner Gap", cornerGap.first, cornerBend, cornerGap.second)
        val eastGap = GeoCoordinate(0.010, 3.000) to GeoCoordinate(0.015, 3.000)
        val eastSquare = TrailGraphSquareGrid.regionContaining(eastGap.first)
        val eastGraph = bentTrailGraph(60L, "East Gap", eastGap.first, GeoCoordinate(0.0125, 3.0015), eastGap.second)
        val provider = SquareFakeTrailGraphProvider(
            remoteByRegion = mapOf(nw to cornerGraph, sw to cornerGraph, se to cornerGraph, eastSquare to eastGraph),
            allowSpeculativePrefetch = false,
            allowInteractivePrefetch = true
        )
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), provider)
        try {
            emitTwoGapsWithPause(harness, cornerGap, eastGap, Duration.ofMinutes(15))
            provider.cachedRegionsConsulted.clear()
            provider.fetchedRegions.clear()
            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()

            assertThat(provider.fetchedRegions.map { it.first }).containsExactly(nw, sw, se, eastSquare).inOrder()
            assertThat(provider.cachedRegionsConsulted).containsExactly(nw, sw, se, eastSquare).inOrder()
            assertThat(provider.cachedRegionsConsulted.any { it.x in (se.x + 1) until eastSquare.x }).isFalse()
            assertThat(saved.route.any { abs(it.latitude - cornerBend.latitude) < 1e-4 }).isTrue()
            assertThat(saved.route.any { abs(it.longitude - 3.0015) < 1e-4 }).isTrue()
            assertThat(saved.route.count { it.boundary == RouteBoundary.PAUSED }).isEqualTo(1)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun uninterruptedWalkConsultsOnlyWalkedSquareWithoutStopTimeFetches() = runTest {
        val westSquare = TrailGraphSquareGrid.regionContaining(WEST_COORDS.first())
        val provider = SquareFakeTrailGraphProvider(
            cachedByRegion = mutableMapOf(
                westSquare to northTrailGraph(10L, "West Path", 12.0101, 46.9999, 47.0011)
            )
        )
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), provider)
        try {
            harness.controller.start()
            emitWalk(harness, WEST_COORDS)
            provider.cachedRegionsConsulted.clear()
            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()

            assertThat(provider.cachedRegionsConsulted).containsExactly(westSquare)
            assertThat(provider.prefetchRegionsAsked.none { !it.second }).isTrue()
            assertThat(saved.title).contains("West Path")
            assertThat(saved.route.all { abs(it.longitude - 12.0101) < 1e-5 }).isTrue()
            assertThat(saved.route.none { it.boundary == RouteBoundary.PAUSED }).isTrue()
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun recoveryFinalizingStoppedAndNeedsDecisionJournalsSplitAtResumedPoints() = runTest {
        val westSquare = TrailGraphSquareGrid.regionContaining(WEST_COORDS.first())
        val eastSquare = TrailGraphSquareGrid.regionContaining(EAST_COORDS.first())
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val t0 = TestClock().now().toEpochMilli()

        val finishedDir = tempFolder.newFolder("recovered-finished-pause")
        seedTwoLegJournal(finishedDir, dispatcher, t0, finishAtMillis = t0 + 3_630_000L)
        val finishedProvider = twoLegCachedProvider(westSquare, eastSquare)
        val finishedHarness = createHarness(dispatcher, finishedProvider, journalDir = finishedDir)
        try {
            finishedHarness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(finishedHarness.controller.state.value.phase).isEqualTo(RecordingPhase.IDLE)
            assertThat(finishedProvider.cachedRegionsConsulted).containsExactly(westSquare, eastSquare).inOrder()
            assertThat(finishedProvider.prefetchRegionsAsked).isEmpty()
            val prepared = requireNotNull(finishedHarness.hikeRepository.lastFinalizedPrepared)
            assertThat(prepared.matchResult?.matchedLegCount).isEqualTo(4)
            assertThat(prepared.route[3].boundary).isEqualTo(RouteBoundary.PAUSED)
        } finally {
            finishedHarness.scope.cancel()
        }

        val staleDir = tempFolder.newFolder("recovered-needs-decision")
        seedTwoLegJournal(staleDir, dispatcher, t0, finishAtMillis = null)
        val staleProvider = twoLegCachedProvider(westSquare, eastSquare)
        val staleHarness = createHarness(dispatcher, staleProvider, journalDir = staleDir)
        try {
            staleHarness.clock.advanceBy(Duration.ofMinutes(120))
            staleHarness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(staleHarness.controller.state.value.recoveryState)
                .isInstanceOf(RecordingRecoveryState.NeedsDecision::class.java)
            val saved = staleHarness.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            assertThat(staleProvider.cachedRegionsConsulted).containsExactly(westSquare, eastSquare).inOrder()
            assertThat(saved.route[3].boundary).isEqualTo(RouteBoundary.PAUSED)
            assertThat(staleHarness.hikeRepository.lastFinalizedPrepared?.matchResult?.matchedLegCount).isEqualTo(4)
        } finally {
            staleHarness.scope.cancel()
        }
    }

    @Test
    fun recoveryAutoResumeAndManualResumeLiveMatchSplitAtResumedPoints() = runTest {
        val westSquare = TrailGraphSquareGrid.regionContaining(WEST_COORDS.first())
        val eastSquare = TrailGraphSquareGrid.regionContaining(EAST_COORDS.first())
        val farSquare = TrailGraphSquareGrid.regionContaining(GeoCoordinate(47.0000, 18.0100))
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val t0 = TestClock().now().toEpochMilli()

        val activeDir = tempFolder.newFolder("recovered-active-pause")
        seedSingleLegJournal(activeDir, dispatcher, t0)
        val activeProvider = twoLegCachedProvider(westSquare, eastSquare)
        val activeHarness = createHarness(dispatcher, activeProvider, journalDir = activeDir)
        try {
            activeHarness.clock.advanceBy(Duration.ofMinutes(2))
            activeHarness.controller.recoverOpenSession(automaticallyResume = true)
            assertThat(activeHarness.controller.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
            emitWalk(activeHarness, EAST_COORDS)
            assertThat(activeHarness.controller.stats.value.currentTrail?.name).isEqualTo("East Path")
            assertThat(activeProvider.cachedRegionsConsulted.toSet()).containsExactly(westSquare, eastSquare)

            activeProvider.cachedRegionsConsulted.clear()
            val saved = activeHarness.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            assertThat(activeProvider.cachedRegionsConsulted).containsExactly(westSquare, eastSquare).inOrder()
            assertThat(saved.route[3].boundary).isEqualTo(RouteBoundary.PAUSED)
        } finally {
            activeHarness.scope.cancel()
        }

        val resumeDir = tempFolder.newFolder("recovered-resume-multi-leg")
        seedTwoLegJournal(resumeDir, dispatcher, t0, finishAtMillis = null)
        val resumeProvider = SquareFakeTrailGraphProvider(
            cachedByRegion = mutableMapOf(
                westSquare to northTrailGraph(10L, "West Path", 12.0101, 46.9999, 47.0011),
                eastSquare to northTrailGraph(20L, "East Path", 15.0101, 46.9999, 47.0011),
                farSquare to northTrailGraph(30L, "Far East Path", 18.0101, 46.9999, 47.0011)
            )
        )
        val resumeHarness = createHarness(dispatcher, resumeProvider, journalDir = resumeDir)
        try {
            resumeHarness.clock.advanceBy(Duration.ofMinutes(120))
            resumeHarness.controller.recoverOpenSession(automaticallyResume = true)
            resumeHarness.controller.resume()
            emitWalk(
                resumeHarness,
                listOf(
                    GeoCoordinate(47.0000, 18.0100),
                    GeoCoordinate(47.0005, 18.0100),
                    GeoCoordinate(47.0010, 18.0100)
                )
            )
            assertThat(resumeHarness.controller.stats.value.currentTrail?.name).isEqualTo("Far East Path")
            assertThat(resumeProvider.cachedRegionsConsulted.toSet())
                .containsExactly(westSquare, eastSquare, farSquare)
            assertThat(
                resumeProvider.cachedRegionsConsulted.any {
                    it.x in (westSquare.x + 1) until eastSquare.x ||
                        it.x in (eastSquare.x + 1) until farSquare.x
                }
            ).isFalse()
        } finally {
            resumeHarness.scope.cancel()
        }
    }

    @Test
    fun gapPrefetchEnforcesDownloadCapAndTimeBudgetAcrossPause() = runTest {
        val westGap = GeoCoordinate(47.0000, 12.0100) to GeoCoordinate(47.3000, 12.0100)
        val eastGap = GeoCoordinate(47.0000, 15.0100) to GeoCoordinate(47.3000, 15.0100)
        val expectedWest = TrailGraphCorridor.regionsAlong(TrailLegEnds(westGap.first, westGap.second))
        val expectedEast = TrailGraphCorridor.regionsAlong(TrailLegEnds(eastGap.first, eastGap.second))

        val capProvider = SquareFakeTrailGraphProvider(allowSpeculativePrefetch = false)
        val capHarness = createHarness(UnconfinedTestDispatcher(testScheduler), capProvider)
        try {
            emitTwoGapsWithPause(capHarness, westGap, eastGap, Duration.ofMinutes(120))
            capHarness.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            val asked = capProvider.prefetchRegionsAsked.filter { !it.second }.map { it.first }
            assertThat(asked).hasSize(TrailGraphCorridor.MAXIMUM_GAP_REGIONS)
            assertThat((expectedWest + expectedEast).toSet()).containsAtLeastElementsIn(asked)
            assertThat(asked.any { it.x in (expectedWest[0].x + 1) until expectedEast[0].x }).isFalse()
        } finally {
            capHarness.scope.cancel()
        }

        val slowProvider = SquareFakeTrailGraphProvider(allowSpeculativePrefetch = false, prefetchDelayMillis = 3_000L)
        val slowHarness = createHarness(StandardTestDispatcher(testScheduler), slowProvider)
        try {
            slowHarness.controller.start()
            testScheduler.runCurrent()
            emitFixAndRun(slowHarness, westGap.first)
            slowHarness.clock.advanceBy(Duration.ofMinutes(120))
            emitFixAndRun(slowHarness, westGap.second)
            slowHarness.controller.pause()
            testScheduler.runCurrent()
            slowHarness.clock.advanceBy(Duration.ofMinutes(30))
            slowHarness.controller.resume()
            testScheduler.runCurrent()
            emitFixAndRun(slowHarness, eastGap.first)
            slowHarness.clock.advanceBy(Duration.ofMinutes(120))
            emitFixAndRun(slowHarness, eastGap.second)

            val stopJob = launch {
                val saved = slowHarness.controller.stop(customName = null, offeredTitle = null).getOrThrow()
                assertThat(saved.route.count { it.boundary == RouteBoundary.PAUSED }).isEqualTo(1)
            }
            advanceTimeBy(10_000L)
            testScheduler.advanceUntilIdle()
            stopJob.join()
            assertThat(slowProvider.prefetchRegionsAsked.count { !it.second }).isAtMost(3)
        } finally {
            slowHarness.scope.cancel()
        }
    }

    @Test
    fun missingSquaresFallBackToRawRouteWhilePreservingOriginalPauseBreaks() = runTest {
        val westSquare = TrailGraphSquareGrid.regionContaining(WEST_COORDS.first())
        val eastSquare = TrailGraphSquareGrid.regionContaining(EAST_COORDS.first())
        val provider = SquareFakeTrailGraphProvider(allowSpeculativePrefetch = false)
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler), provider)
        try {
            harness.controller.start()
            emitWalk(harness, WEST_COORDS)
            harness.controller.pause()
            harness.clock.advanceBy(Duration.ofMinutes(20))
            harness.controller.resume()
            emitWalk(harness, EAST_COORDS)

            provider.cachedRegionsConsulted.clear()
            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()

            assertThat(provider.cachedRegionsConsulted).containsExactly(westSquare, eastSquare).inOrder()
            assertThat(saved.route.map { it.coordinate }).isEqualTo(WEST_COORDS + EAST_COORDS)
            assertThat(saved.route[3].boundary).isEqualTo(RouteBoundary.PAUSED)
            assertThat(harness.hikeRepository.lastFinalizedPrepared?.rawRoute).isEmpty()
        } finally {
            harness.scope.cancel()
        }
    }

    private suspend fun emitWalk(harness: Harness, coords: List<GeoCoordinate>) {
        coords.forEachIndexed { index, coord ->
            if (index > 0) harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.locationFeed.emitFix(fixAt(coord, harness.clock))
        }
    }

    private suspend fun emitTwoGapsWithPause(
        harness: Harness,
        westGap: Pair<GeoCoordinate, GeoCoordinate>,
        eastGap: Pair<GeoCoordinate, GeoCoordinate>,
        gapDuration: Duration
    ) {
        harness.controller.start()
        harness.locationFeed.emitFix(fixAt(westGap.first, harness.clock))
        harness.clock.advanceBy(gapDuration)
        harness.locationFeed.emitFix(fixAt(westGap.second, harness.clock))
        harness.controller.pause()
        harness.clock.advanceBy(Duration.ofMinutes(30))
        harness.controller.resume()
        harness.locationFeed.emitFix(fixAt(eastGap.first, harness.clock))
        harness.clock.advanceBy(gapDuration)
        harness.locationFeed.emitFix(fixAt(eastGap.second, harness.clock))
    }

    private suspend fun kotlinx.coroutines.test.TestScope.emitFixAndRun(harness: Harness, coord: GeoCoordinate) {
        harness.locationFeed.emitFix(fixAt(coord, harness.clock))
        testScheduler.runCurrent()
    }

    private fun twoLegCachedProvider(westSquare: TrailGraphRegion, eastSquare: TrailGraphRegion) =
        SquareFakeTrailGraphProvider(
            cachedByRegion = mutableMapOf(
                westSquare to northTrailGraph(10L, "West Path", 12.0101, 46.9999, 47.0011),
                eastSquare to northTrailGraph(20L, "East Path", 15.0101, 46.9999, 47.0011)
            )
        )

    private suspend fun seedSingleLegJournal(dir: File, dispatcher: CoroutineDispatcher, t0: Long) {
        val journal = TrackJournal(dir, TestClock(), dispatcher)
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = t0, title = "Crash Hike")
        WEST_COORDS.forEachIndexed { idx, coord ->
            journal.append(RecordingPoint(coord.latitude, coord.longitude, t0 + idx * 10_000L, 5.0))
        }
        journal.close()
    }

    private suspend fun seedTwoLegJournal(dir: File, dispatcher: CoroutineDispatcher, t0: Long, finishAtMillis: Long?) {
        val journal = TrackJournal(dir, TestClock(), dispatcher)
        journal.start(sessionId = UUID.randomUUID().toString(), startedAtEpochMillis = t0, title = "Seeded Hike")
        WEST_COORDS.forEachIndexed { idx, coord ->
            journal.append(RecordingPoint(coord.latitude, coord.longitude, t0 + idx * 10_000L, 5.0))
        }
        journal.pause(t0 + 30_000L)
        journal.resume(t0 + 3_600_000L)
        EAST_COORDS.forEachIndexed { idx, coord ->
            journal.append(
                RecordingPoint(
                    latitude = coord.latitude,
                    longitude = coord.longitude,
                    timestampEpochMillis = t0 + 3_600_000L + idx * 10_000L,
                    horizontalAccuracyMeters = 5.0,
                    flags = if (idx == 0) RecordingPointFlags.RESUMED else RecordingPointFlags.NONE
                )
            )
        }
        if (finishAtMillis != null) journal.finish(finishAtMillis) else journal.close()
    }

    private fun northTrailGraph(wayId: Long, name: String, lon: Double, startLat: Double, endLat: Double): TrailGraph {
        val south = TrailGraphNode(wayId * 10 + 1, startLat, lon)
        val north = TrailGraphNode(wayId * 10 + 2, endLat, lon)
        val length = RouteGeometry.distanceMeters(south.coordinate, north.coordinate)
        return TrailGraph(
            nodes = listOf(south, north),
            edges = listOf(TrailGraphEdge(TrailGraphEdgeId(wayId, 0), south.id, north.id, length, name = name))
        )
    }

    private fun bentTrailGraph(
        wayId: Long,
        name: String,
        start: GeoCoordinate,
        mid: GeoCoordinate,
        end: GeoCoordinate
    ): TrailGraph {
        val n1 = TrailGraphNode(wayId * 10 + 1, start.latitude, start.longitude)
        val n2 = TrailGraphNode(wayId * 10 + 2, mid.latitude, mid.longitude)
        val n3 = TrailGraphNode(wayId * 10 + 3, end.latitude, end.longitude)
        return TrailGraph(
            nodes = listOf(n1, n2, n3),
            edges = listOf(
                TrailGraphEdge(
                    TrailGraphEdgeId(wayId, 0),
                    n1.id,
                    n2.id,
                    RouteGeometry.distanceMeters(start, mid),
                    name = name
                ),
                TrailGraphEdge(
                    TrailGraphEdgeId(wayId, 1),
                    n2.id,
                    n3.id,
                    RouteGeometry.distanceMeters(mid, end),
                    name = name
                )
            )
        )
    }

    private fun createHarness(
        dispatcher: CoroutineDispatcher,
        trailGraphProvider: TrailGraphProvider,
        journalDir: File = tempFolder.newFolder()
    ): Harness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(journalDir, hikeClock, dispatcher, flushScope = scope)
        val locationFeed = LocalFakeLocationFeed()
        val hikeRepository = LocalFakeHikeRepository()
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
            poster = LocalFakeNotificationPoster(),
            clock = clock
        )
        val reminderController = DefaultHikeReminderController(
            notifier = LocalFakeHikeReminderNotifier(),
            userSettingsRepository = userSettingsRepository,
            clock = hikeClock,
            applicationScope = scope
        )
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = trailGraphProvider,
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
            journal = journal,
            notificationController = notificationController,
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = reminderController,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return Harness(clock, scope, locationFeed, hikeRepository, controller)
    }

    private fun fixAt(coord: GeoCoordinate, clock: TestClock): LocationFix = LocationFix(
        latitude = coord.latitude,
        longitude = coord.longitude,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 5.0,
        elevationMeters = 540.0,
        verticalAccuracyMeters = 3.0,
        speedMps = 1.4
    )

    private data class Harness(
        val clock: TestClock,
        val scope: CoroutineScope,
        val locationFeed: LocalFakeLocationFeed,
        val hikeRepository: LocalFakeHikeRepository,
        val controller: DefaultRecordingController
    )

    private companion object {
        val WEST_COORDS = listOf(
            GeoCoordinate(47.0000, 12.0100),
            GeoCoordinate(47.0005, 12.0100),
            GeoCoordinate(47.0010, 12.0100)
        )
        val EAST_COORDS = listOf(
            GeoCoordinate(47.0000, 15.0100),
            GeoCoordinate(47.0005, 15.0100),
            GeoCoordinate(47.0010, 15.0100)
        )
    }
}

private class SquareFakeTrailGraphProvider(
    private val cachedByRegion: MutableMap<TrailGraphRegion, TrailGraph> = mutableMapOf(),
    private val remoteByRegion: Map<TrailGraphRegion, TrailGraph> = emptyMap(),
    private val allowSpeculativePrefetch: Boolean = true,
    private val allowInteractivePrefetch: Boolean = true,
    private val prefetchDelayMillis: Long = 0L
) : TrailGraphProvider {
    val cachedRegionsConsulted = mutableListOf<TrailGraphRegion>()
    val prefetchRegionsAsked = mutableListOf<Pair<TrailGraphRegion, Boolean>>()
    val fetchedRegions = mutableListOf<Pair<TrailGraphRegion, Boolean>>()

    override suspend fun assembledGraph(covering: List<GeoCoordinate>): AssembledTrailGraph =
        assembledGraphForRuns(runs = listOf(covering), marginMeters = 0.0)

    override suspend fun assembledGraphForRuns(
        runs: List<List<GeoCoordinate>>,
        marginMeters: Double
    ): AssembledTrailGraph = AssembledTrailGraph(graph = cachedGraphOnlyForRuns(runs, marginMeters))

    override suspend fun cachedGraphOnly(covering: List<GeoCoordinate>): TrailGraph? =
        cachedGraphOnlyForRuns(runs = listOf(covering), marginMeters = 0.0)

    override suspend fun cachedGraphOnlyForRuns(runs: List<List<GeoCoordinate>>, marginMeters: Double): TrailGraph? {
        val regions = TrailGraphCorridor.regionsCoveringRuns(
            runs = runs,
            marginMeters = marginMeters,
            maxRegions = TrailGraphProvider.MAX_ASSEMBLED_REGIONS
        )
        var combined = TrailGraph.Empty
        for (region in regions) {
            cachedRegionsConsulted.add(region)
            val cached = cachedByRegion[region]
            if (cached != null) combined = TrailGraph.merge(listOf(combined, cached))
        }
        return if (combined.isEmpty) null else combined
    }

    override suspend fun prefetchAround(coordinate: GeoCoordinate, speculative: Boolean): Boolean {
        val region = TrailGraphSquareGrid.regionContaining(coordinate)
        prefetchRegionsAsked.add(region to speculative)
        if (prefetchDelayMillis > 0L) delay(prefetchDelayMillis)
        val allowed = if (speculative) allowSpeculativePrefetch else allowInteractivePrefetch
        val cached = region in cachedByRegion
        if (!cached && allowed) {
            fetchedRegions.add(region to speculative)
            remoteByRegion[region]?.let { cachedByRegion[region] = it }
        }
        return cached || allowed
    }
}
