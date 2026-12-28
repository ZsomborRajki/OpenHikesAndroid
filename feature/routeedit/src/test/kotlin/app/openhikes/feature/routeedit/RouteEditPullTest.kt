package app.openhikes.feature.routeedit

import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.gpx.GpxParser
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditSources
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.RouteTrimLine
import app.openhikes.core.model.RoutedStretchWay
import app.openhikes.core.testing.FakeRouteStretchRouter
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.parseSingle
import app.openhikes.core.ui.haptics.InteractionHaptic
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import kotlin.math.abs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RouteEditPullTest {
    private val testDispatcher = StandardTestDispatcher()
    private val baseMillis = 1_780_000_000_000L

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private data class Harness(
        val hike: Hike,
        val repo: FakeHikeRepository,
        val router: FakeRouteStretchRouter,
        val overlayState: RouteEditOverlayState,
        val viewModel: RouteEditViewModel
    )

    private fun twoRunTimedHike(): Hike {
        val gpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="OpenHikes">
              <trk>
                <name>Two Runs</name>
                <trkseg>
                  <trkpt lat="47.0" lon="12.0"><time>2026-06-01T08:00:00Z</time></trkpt>
                  <trkpt lat="47.002" lon="12.0"><time>2026-06-01T08:03:00Z</time></trkpt>
                </trkseg>
                <trkseg>
                  <trkpt lat="47.002" lon="12.1"><time>2026-06-01T08:10:00Z</time></trkpt>
                  <trkpt lat="47.004" lon="12.1"><time>2026-06-01T08:13:00Z</time></trkpt>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent()
        val track = (GpxParser.parseAll(gpx.encodeToByteArray()) as GpxParseResult.Success).value.first()
        return Hike(
            id = HikeId("two-runs"),
            title = track.name.orEmpty(),
            distanceMeters = track.distanceMeters,
            dateEpochMillis = track.startTimeEpochMillis ?: baseMillis,
            durationSeconds = RouteTrim.recordedSeconds(track.route),
            route = track.route
        )
    }

    private fun TestScope.openEditor(
        hike: Hike,
        router: FakeRouteStretchRouter = FakeRouteStretchRouter(),
        overlayState: RouteEditOverlayState = RouteEditOverlayState(),
        repo: FakeHikeRepository = FakeHikeRepository(listOf(hike)),
        claims: MapClaimCoordinator = MapClaimCoordinator()
    ): Harness {
        val viewModel = RouteEditViewModel(
            rawHikeId = hike.id.value,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            trailWalkController = FakeTrailWalkController(),
            routeStretchRouter = router,
            mapClaimCoordinator = claims,
            routeEditOverlayState = overlayState,
            defaultDispatcher = testDispatcher
        )
        advanceUntilIdle()
        return Harness(hike, repo, router, overlayState, viewModel)
    }

    private fun TestScope.pullAndAssertPreview(
        harness: Harness,
        start: GeoCoordinate,
        via: GeoCoordinate,
        reachMeters: Double = 70.0,
        expectedLon: Double
    ) {
        val handler = requireNotNull(harness.overlayState.interactionHandler)
        assertThat(handler.onBeginPull(start, reachMeters = reachMeters)).isTrue()
        handler.onMovePull(via)
        val preview = requireNotNull(harness.overlayState.overlay.value)
        assertThat(preview.pullBandCoordinates.first().longitude).isWithin(1e-6).of(expectedLon)
        assertThat(preview.pullBandCoordinates.last().longitude).isWithin(1e-6).of(expectedLon)
        val coverStaysOnRun = preview.pullCoverSegments.single().all { abs(it.longitude - expectedLon) < 0.01 }
        assertThat(coverStaysOnRun).isTrue()
        handler.onEndPull(via, movedEnough = true)
        advanceUntilIdle()
    }

    private suspend fun TestScope.saveAndExportGpx(harness: Harness): Pair<Hike, List<RouteCoordinate>> {
        harness.viewModel.onSave()
        advanceUntilIdle()
        assertThat(harness.viewModel.uiState.value.saveCompleted).isTrue()
        val saved = harness.repo.observeHike(harness.hike.id).first()!!
        val exported = GpxExporter.export(saved, ZoneOffset.UTC)
        val reparsed = (GpxParser.parseSingle(exported.xml.encodeToByteArray()) as GpxParseResult.Success).value
        return saved to reparsed.route
    }

    @Test
    fun cancellingAPullAfterSwitchingHikesLeavesTheNewEditorOnTheMap() = runTest(testDispatcher) {
        checkEditorReplacement(HikeId("another-hike"))
    }

    @Test
    fun cancellingAPullAfterReopeningTheSameHikeLeavesTheNewEditorOnTheMap() = runTest(testDispatcher) {
        checkEditorReplacement(twoRunTimedHike().id)
    }

    @Test
    fun liftingAfterReopeningTheSameHikeCannotRerouteEitherSession() = runTest(testDispatcher) {
        val first = openEditor(twoRunTimedHike())
        val oldHandler = requireNotNull(first.overlayState.interactionHandler)
        val start = GeoCoordinate(47.0018, 12.0)
        val via = GeoCoordinate(47.0018, 12.0003)
        assertThat(oldHandler.onBeginPull(start, reachMeters = 70.0)).isTrue()
        oldHandler.onMovePull(via)

        val second = openEditor(first.hike, overlayState = first.overlayState)
        oldHandler.onEndPull(via, movedEnough = true)
        advanceUntilIdle()

        assertThat(first.router.requests).isEmpty()
        assertThat(second.router.requests).isEmpty()
        assertThat(oldHandler.onBeginPull(start, reachMeters = 70.0)).isFalse()
    }

    private fun TestScope.checkEditorReplacement(nextId: HikeId) {
        val claims = MapClaimCoordinator()
        val first = openEditor(twoRunTimedHike(), claims = claims)
        val state = first.overlayState
        val oldHandler = requireNotNull(state.interactionHandler)
        assertThat(oldHandler.onBeginPull(GeoCoordinate(47.0018, 12.0), reachMeters = 70.0)).isTrue()

        openEditor(first.hike.copy(id = nextId), overlayState = state, claims = claims)
        val current = requireNotNull(state.interactionHandler)
        assertThat(current.onBeginPull(GeoCoordinate(47.0022, 12.1), reachMeters = 70.0)).isTrue()
        val preview = requireNotNull(state.overlay.value)

        oldHandler.onCancelPull()
        assertThat(state.overlay.value).isSameInstanceAs(preview)
        // A late lift must find no local pull to commit, even though its overlay is no longer ours.
        oldHandler.onEndPull(GeoCoordinate(47.0018, 12.0003), movedEnough = true)
        advanceUntilIdle()
        assertThat(first.router.requests).isEmpty()

        ViewModelStore().apply { put("first", first.viewModel) }.clear()
        assertThat(state.overlay.value).isSameInstanceAs(preview)
        assertThat(state.interactionHandler).isSameInstanceAs(current)
        assertThat(claims.activeClaim.value?.hiddenRouteHikeId).isEqualTo(nextId)
        current.onCancelPull()
        assertThat(state.overlay.value?.pullBandCoordinates).isEmpty()
    }

    @Test
    fun cancellingAPullAfterTheEditorClearsDoesNotRestoreTheLine() = runTest(testDispatcher) {
        val editor = openEditor(twoRunTimedHike())
        val handler = requireNotNull(editor.overlayState.interactionHandler)
        assertThat(handler.onBeginPull(GeoCoordinate(47.0018, 12.0), reachMeters = 70.0)).isTrue()

        ViewModelStore().apply { put("editor", editor.viewModel) }.clear()
        handler.onCancelPull()

        assertThat(editor.overlayState.overlay.value).isNull()
        assertThat(editor.overlayState.interactionHandler).isNull()
    }

    @Test
    fun onlyGrabbingTheLineGivesFeedbackOncePerPull() = runTest(testDispatcher) {
        val harness = openEditor(twoRunTimedHike())
        val handler = requireNotNull(harness.overlayState.interactionHandler)
        harness.viewModel.haptics.test {
            assertThat(handler.onBeginPull(GeoCoordinate(47.0, 12.0), reachMeters = 70.0)).isFalse()
            expectNoEvents()
            assertThat(handler.onBeginPull(GeoCoordinate(47.0018, 12.0), reachMeters = 70.0)).isTrue()
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.TARGET_HIT)
            handler.onMovePull(GeoCoordinate(47.0018, 12.0003))
            handler.onCancelPull()
            expectNoEvents()
        }
    }

    @Test
    fun twoRunPullBeforePauseUnmappedKeepsPreviewRouterSaveUndoReopenAndGpxConsistent() = runTest(testDispatcher) {
        val harness = openEditor(twoRunTimedHike())
        pullAndAssertPreview(
            harness = harness,
            start = GeoCoordinate(47.0018, 12.0),
            via = GeoCoordinate(47.0018, 12.0003),
            expectedLon = 12.0
        )

        val request = harness.router.requests.single()
        assertThat(request.first.longitude).isWithin(1e-6).of(12.0)
        assertThat(request.second).isEqualTo(GeoCoordinate(47.002, 12.0))
        assertThat(harness.viewModel.uiState.value.unmappedPullCount).isEqualTo(1)

        val (saved, reparsed) = saveAndExportGpx(harness)
        assertThat(saved.distanceMeters).isWithin(25.0).of(458.0)
        assertThat(saved.route.count { it.isPauseBoundary }).isEqualTo(1)
        assertThat(saved.route.first().timestampEpochMillis).isEqualTo(harness.hike.route.first().timestampEpochMillis)
        assertThat(saved.route.takeLast(2)).containsExactly(harness.hike.route[2], harness.hike.route[3]).inOrder()
        assertThat(RouteTrim.recordedSeconds(saved.route)).isWithin(1.0).of(360.0)
        assertThat(reparsed.count { it.isPauseBoundary }).isEqualTo(1)
        assertThat(reparsed.takeLast(2)).containsExactly(harness.hike.route[2], harness.hike.route[3]).inOrder()
        assertThat(RouteGeometry.routeLengthMeters(reparsed)).isWithin(0.5).of(saved.distanceMeters)

        val reopened = openEditor(harness.hike, harness.router, harness.overlayState, harness.repo).viewModel
        assertThat(reopened.uiState.value.hasOriginal).isTrue()
        assertThat(reopened.uiState.value.canUndo).isTrue()
        reopened.onAction(RouteEditAction.UndoStep)
        advanceUntilIdle()
        reopened.onSave()
        advanceUntilIdle()
        assertThat(harness.repo.observeHike(harness.hike.id).first()!!.route).isEqualTo(harness.hike.route)
    }

    @Test
    fun twoRunPullBeforePauseMappedUpdatesOnlyRunOne() = runTest(testDispatcher) {
        val router = FakeRouteStretchRouter { from, to, through ->
            val mid = through ?: GeoCoordinate((from.latitude + to.latitude) / 2.0, from.longitude)
            RoutedStretchWay(coordinates = listOf(from, mid, to), isMapped = true)
        }
        val harness = openEditor(twoRunTimedHike(), router)
        pullAndAssertPreview(
            harness = harness,
            start = GeoCoordinate(47.0018, 12.0),
            via = GeoCoordinate(47.0018, 12.0003),
            expectedLon = 12.0
        )
        assertThat(harness.viewModel.uiState.value.unmappedPullCount).isEqualTo(0)

        val (saved, reparsed) = saveAndExportGpx(harness)
        assertThat(saved.distanceMeters).isLessThan(500.0)
        assertThat(saved.route.takeLast(2)).containsExactly(harness.hike.route[2], harness.hike.route[3]).inOrder()
        assertThat(reparsed.count { it.isPauseBoundary }).isEqualTo(1)
    }

    @Test
    fun twoRunPullAfterPauseUnmappedKeepsPreviewRouterSaveUndoReopenAndGpxConsistent() = runTest(testDispatcher) {
        val harness = openEditor(twoRunTimedHike())
        pullAndAssertPreview(
            harness = harness,
            start = GeoCoordinate(47.0022, 12.1),
            via = GeoCoordinate(47.0022, 12.1003),
            expectedLon = 12.1
        )

        val request = harness.router.requests.single()
        assertThat(request.first).isEqualTo(GeoCoordinate(47.002, 12.1))
        assertThat(request.second.longitude).isWithin(1e-6).of(12.1)
        assertThat(harness.viewModel.uiState.value.unmappedPullCount).isEqualTo(1)

        val (saved, reparsed) = saveAndExportGpx(harness)
        assertThat(saved.distanceMeters).isWithin(25.0).of(458.0)
        assertThat(saved.route.take(3)).containsExactlyElementsIn(harness.hike.route.take(3)).inOrder()
        assertThat(saved.route.last().timestampEpochMillis).isEqualTo(harness.hike.route.last().timestampEpochMillis)
        assertThat(RouteTrim.recordedSeconds(saved.route)).isWithin(1.0).of(360.0)
        assertThat(reparsed.count { it.isPauseBoundary }).isEqualTo(1)
        assertThat(reparsed.take(3)).containsExactlyElementsIn(harness.hike.route.take(3)).inOrder()

        val reopened = openEditor(harness.hike, harness.router, harness.overlayState, harness.repo).viewModel
        reopened.onAction(RouteEditAction.UndoStep)
        advanceUntilIdle()
        reopened.onSave()
        advanceUntilIdle()
        assertThat(harness.repo.observeHike(harness.hike.id).first()!!.route).isEqualTo(harness.hike.route)
    }

    @Test
    fun twoRunPullAfterPauseMappedUpdatesOnlyRunTwo() = runTest(testDispatcher) {
        val router = FakeRouteStretchRouter { from, to, through ->
            val mid = through ?: GeoCoordinate((from.latitude + to.latitude) / 2.0, from.longitude)
            RoutedStretchWay(coordinates = listOf(from, mid, to), isMapped = true)
        }
        val harness = openEditor(twoRunTimedHike(), router)
        pullAndAssertPreview(
            harness = harness,
            start = GeoCoordinate(47.0022, 12.1),
            via = GeoCoordinate(47.0022, 12.1003),
            expectedLon = 12.1
        )
        assertThat(harness.viewModel.uiState.value.unmappedPullCount).isEqualTo(0)

        val (saved, reparsed) = saveAndExportGpx(harness)
        assertThat(saved.distanceMeters).isLessThan(500.0)
        assertThat(saved.route.take(3)).containsExactlyElementsIn(harness.hike.route.take(3)).inOrder()
        assertThat(reparsed.count { it.isPauseBoundary }).isEqualTo(1)
    }

    @Test
    fun recordingPausePreservesPauseAndActiveTimeFromBothSides() = runTest(testDispatcher) {
        val route = listOf(
            RouteCoordinate(47.0, 12.0, timestampEpochMillis = baseMillis),
            RouteCoordinate(47.002, 12.0, timestampEpochMillis = baseMillis + 180_000L),
            RouteCoordinate(
                47.002,
                12.0001,
                timestampEpochMillis = baseMillis + 600_000L,
                boundary = RouteBoundary.PAUSED
            ),
            RouteCoordinate(47.004, 12.0001, timestampEpochMillis = baseMillis + 780_000L)
        )
        val hike = Hike(
            id = HikeId("recording-pause"),
            title = "Recording Pause",
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            dateEpochMillis = baseMillis,
            durationSeconds = RouteTrim.recordedSeconds(route),
            route = route
        )
        val harness = openEditor(hike)
        val handler = requireNotNull(harness.overlayState.interactionHandler)
        assertThat(handler.onBeginPull(GeoCoordinate(47.0018, 12.0), reachMeters = 70.0)).isTrue()
        handler.onMovePull(GeoCoordinate(47.0018, 11.9997))
        assertThat(harness.overlayState.overlay.value?.pullBandCoordinates?.last()).isEqualTo(route[1].coordinate)
        handler.onEndPull(GeoCoordinate(47.0018, 11.9997), movedEnough = true)
        advanceUntilIdle()

        assertThat(handler.onBeginPull(GeoCoordinate(47.0022, 12.0001), reachMeters = 70.0)).isTrue()
        handler.onMovePull(GeoCoordinate(47.0022, 12.0004))
        assertThat(harness.overlayState.overlay.value?.pullBandCoordinates?.first()).isEqualTo(route[2].coordinate)
        handler.onEndPull(GeoCoordinate(47.0022, 12.0004), movedEnough = true)
        advanceUntilIdle()

        val (saved, _) = saveAndExportGpx(harness)
        assertThat(saved.route.count { it.isPauseBoundary }).isEqualTo(1)
        val pauseIdx = saved.route.indexOfFirst { it.isPauseBoundary }
        assertThat(saved.route[pauseIdx]).isEqualTo(route[2])
        assertThat(RouteTrim.recordedSeconds(saved.route)).isWithin(1.0).of(360.0)
    }

    @Test
    fun consecutiveBreaksPreserveBothPausesLonePointAndThreeGpxSegments() = runTest(testDispatcher) {
        val route = listOf(
            RouteCoordinate(47.0, 12.0, timestampEpochMillis = baseMillis),
            RouteCoordinate(47.002, 12.0, timestampEpochMillis = baseMillis + 180_000L),
            RouteCoordinate(
                47.002,
                12.05,
                timestampEpochMillis = baseMillis + 400_000L,
                boundary = RouteBoundary.PAUSED
            ),
            RouteCoordinate(
                47.002,
                12.1,
                timestampEpochMillis = baseMillis + 600_000L,
                boundary = RouteBoundary.PAUSED
            ),
            RouteCoordinate(47.004, 12.1, timestampEpochMillis = baseMillis + 780_000L)
        )
        val hike = Hike(
            id = HikeId("consec-breaks"),
            title = "Consecutive Breaks",
            distanceMeters = RouteGeometry.routeLengthMeters(route),
            dateEpochMillis = baseMillis,
            route = route
        )
        val harness = openEditor(hike)
        pullAndAssertPreview(
            harness = harness,
            start = GeoCoordinate(47.0018, 12.0),
            via = GeoCoordinate(47.0018, 12.0003),
            expectedLon = 12.0
        )
        pullAndAssertPreview(
            harness = harness,
            start = GeoCoordinate(47.0022, 12.1),
            via = GeoCoordinate(47.0022, 12.1003),
            expectedLon = 12.1
        )
        val (saved, reparsed) = saveAndExportGpx(harness)
        assertThat(saved.route.count { it.isPauseBoundary }).isEqualTo(2)
        assertThat(reparsed.count { it.isPauseBoundary }).isEqualTo(2)
        assertThat(reparsed.any { it.coordinate == route[2].coordinate && it.isPauseBoundary }).isTrue()
        assertThat(saved.distanceMeters).isLessThan(500.0)
    }

    @Test
    fun exactPauseTouchUsesCorrectSideWithoutJoiningRuns() = runTest(testDispatcher) {
        val leftHarness = openEditor(twoRunTimedHike())
        pullAndAssertPreview(
            harness = leftHarness,
            start = GeoCoordinate(47.002, 12.0),
            via = GeoCoordinate(47.0015, 12.0003),
            expectedLon = 12.0
        )
        val (leftSaved, _) = saveAndExportGpx(leftHarness)
        assertThat(leftSaved.distanceMeters).isLessThan(500.0)
        assertThat(leftSaved.route.takeLast(2)).containsExactly(leftHarness.hike.route[2], leftHarness.hike.route[3])

        val rightHarness = openEditor(twoRunTimedHike())
        pullAndAssertPreview(
            harness = rightHarness,
            start = GeoCoordinate(47.002, 12.1),
            via = GeoCoordinate(47.0025, 12.1003),
            expectedLon = 12.1
        )
        val (rightSaved, _) = saveAndExportGpx(rightHarness)
        assertThat(rightSaved.distanceMeters).isLessThan(500.0)
        assertThat(rightSaved.route.take(3)).containsExactlyElementsIn(rightHarness.hike.route.take(3)).inOrder()
    }

    @Test
    fun declinesPullWithTooLittleUsableLineOrTrimmedOutRun() = runTest(testDispatcher) {
        val shortAndLong = listOf(
            RouteCoordinate(47.0, 12.0),
            RouteCoordinate(47.00005, 12.0),
            RouteCoordinate(47.0, 12.00025, boundary = RouteBoundary.PAUSED),
            RouteCoordinate(47.002, 12.00025)
        )
        val shortHarness = openEditor(
            Hike(
                id = HikeId("short-run"),
                title = "Short",
                distanceMeters = RouteGeometry.routeLengthMeters(shortAndLong),
                dateEpochMillis = baseMillis,
                route = shortAndLong
            )
        )
        val shortHandler = requireNotNull(shortHarness.overlayState.interactionHandler)
        assertThat(shortHandler.onBeginPull(GeoCoordinate(47.00002, 12.0), reachMeters = 70.0)).isFalse()

        val twoRunHarness = openEditor(twoRunTimedHike())
        val twoRunHandler = requireNotNull(twoRunHarness.overlayState.interactionHandler)
        assertThat(twoRunHandler.onBeginPull(GeoCoordinate(47.0, 12.0), reachMeters = 70.0)).isFalse()
        assertThat(twoRunHandler.onBeginPull(GeoCoordinate(47.004, 12.1), reachMeters = 70.0)).isFalse()

        val pauseDist = RouteTrimLine.measureRoute(twoRunHarness.hike.route).distances[1]
        twoRunHarness.viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = pauseDist - 8.0))
        assertThat(twoRunHandler.onBeginPull(GeoCoordinate(47.00198, 12.0), reachMeters = 70.0)).isFalse()
        twoRunHarness.viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = pauseDist - 6.0))
        assertThat(twoRunHandler.onBeginPull(GeoCoordinate(47.00197, 12.0), reachMeters = 70.0)).isFalse()
        twoRunHarness.viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = pauseDist))
        assertThat(twoRunHandler.onBeginPull(GeoCoordinate(47.0015, 12.0), reachMeters = 70.0)).isFalse()
        assertThat(twoRunHandler.onBeginPull(GeoCoordinate(47.002, 12.1), reachMeters = 70.0)).isFalse()
    }

    @Test
    fun normalSingleRunPullAndTrimmedRunPullStayBoundedAndUndoCleanly() = runTest(testDispatcher) {
        val singleRun = List(6) { idx ->
            RouteCoordinate(47.0 + idx * 0.001, 12.0, timestampEpochMillis = baseMillis + idx * 60_000L)
        }
        val singleHarness = openEditor(
            Hike(
                id = HikeId("single"),
                title = "Single",
                distanceMeters = RouteGeometry.routeLengthMeters(singleRun),
                dateEpochMillis = baseMillis,
                route = singleRun
            )
        )
        pullAndAssertPreview(
            harness = singleHarness,
            start = GeoCoordinate(47.0025, 12.0),
            via = GeoCoordinate(47.0025, 12.0005),
            reachMeters = 70.0,
            expectedLon = 12.0
        )
        val req = singleHarness.router.requests.single()
        assertThat(RouteGeometry.distanceMeters(req.first, req.second)).isWithin(5.0).of(140.0)
        val (savedSingle, _) = saveAndExportGpx(singleHarness)
        assertThat(savedSingle.route.none { it.isPauseBoundary }).isTrue()

        val trimmedHarness = openEditor(twoRunTimedHike())
        trimmedHarness.viewModel.onAction(RouteEditAction.MoveHandle(isStart = true, meters = 50.0))
        trimmedHarness.viewModel.onAction(RouteEditAction.MoveHandle(isStart = false, meters = 400.0))
        pullAndAssertPreview(
            harness = trimmedHarness,
            start = GeoCoordinate(47.0018, 12.0),
            via = GeoCoordinate(47.0018, 12.0003),
            reachMeters = 200.0,
            expectedLon = 12.0
        )
        val (savedTrimmed, _) = saveAndExportGpx(trimmedHarness)
        assertThat(savedTrimmed.distanceMeters).isLessThan(400.0)
        assertThat(savedTrimmed.route.count { it.isPauseBoundary }).isEqualTo(1)
    }

    @Test
    fun inPlaceRecordingPauseAndJunctionPinchingBehaveConsistently() = runTest(testDispatcher) {
        val inPlaceRoute = listOf(
            RouteCoordinate(47.0, 12.0, timestampEpochMillis = baseMillis),
            RouteCoordinate(47.002, 12.0, timestampEpochMillis = baseMillis + 180_000L),
            RouteCoordinate(
                47.002,
                12.0,
                timestampEpochMillis = baseMillis + 600_000L,
                boundary = RouteBoundary.PAUSED
            ),
            RouteCoordinate(47.004, 12.0, timestampEpochMillis = baseMillis + 780_000L)
        )
        val inPlaceHike = Hike(
            id = HikeId("in-place-pause"),
            title = "In Place",
            distanceMeters = RouteGeometry.routeLengthMeters(inPlaceRoute),
            dateEpochMillis = baseMillis,
            route = inPlaceRoute
        )
        val harness = openEditor(inPlaceHike)
        pullAndAssertPreview(
            harness = harness,
            start = GeoCoordinate(47.0018, 12.0),
            via = GeoCoordinate(47.0018, 12.0003),
            expectedLon = 12.0
        )
        val (saved, reparsed) = saveAndExportGpx(harness)
        assertThat(saved.route.count { it.isPauseBoundary }).isEqualTo(1)
        assertThat(reparsed.count { it.isPauseBoundary }).isEqualTo(1)
        assertThat(RouteTrim.recordedSeconds(saved.route)).isWithin(1.0).of(360.0)

        val session = RouteEditSession(HikeId("junction"))
        val measured = RouteTrimLine.measureRoute(inPlaceRoute)
        val pauseAt = measured.distances[1]
        session.applyLoaded(
            hike = inPlaceHike,
            loadedSources = RouteEditSources(inPlaceRoute),
            measured = measured,
            junctions = listOf(pauseAt - 9.0)
        )
        assertThat(session.pullBounds(aroundMeters = pauseAt - 2.0, reachMeters = 70.0)).isNull()
        assertThat(session.pullBounds(aroundMeters = pauseAt - 20.0, reachMeters = 70.0))
            .isEqualTo((pauseAt - 90.0)..(pauseAt - 9.0))
    }
}

internal fun RouteEditSession.pullBounds(aroundMeters: Double, reachMeters: Double): ClosedFloatingPointRange<Double>? =
    line?.takeIf { !isSelectingStretch && canMakeSteps }?.let { currentLine ->
        RouteEditPull.bounds(
            line = currentLine,
            aroundMeters = aroundMeters,
            reachMeters = reachMeters,
            keptRange = startMeters..maxOf(startMeters, endMeters),
            junctionMeters = junctionMeters,
            runDistanceRange = null,
            forks = lineForks
        )
    }
