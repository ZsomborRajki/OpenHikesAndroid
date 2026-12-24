package app.openhikes.feature.trailmaker

import app.openhikes.core.data.TrailDraftWriteCoordinator
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.model.AssembledTrailGraph
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.TrailLegGap
import app.openhikes.core.model.TrailLegOutage
import app.openhikes.core.model.TrailLegRoute
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStroke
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
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What a save tells of a drawn line that was edited while its paths were looked up. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailMakerSaveDrawnLineViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(testDispatcher)

    private val start = GeoCoordinate(47.0, 12.0)
    private val bend = GeoCoordinate(47.005, 12.006)
    private val end = GeoCoordinate(47.01, 12.0)
    private val beyond = GeoCoordinate(47.02, 12.0)
    private val stroke = TrailStroke(listOf(start, bend, end), 30.0)
    private val offline = TrailLegSnap.Refused(TrailLegOutage.OFFLINE)
    private val unavailable = TrailLegSnap.Refused(TrailLegOutage.UNAVAILABLE)
    private val noPath = TrailLegSnap.Unmapped(TrailLegGap.NO_PATH_BETWEEN)

    @Test
    fun aLineIsToldOfTheSameWayWithAndWithoutAnEdit() = runTest(testDispatcher) {
        for (isEdited in listOf(false, true)) {
            val outOfTime = Screen(this)
            outOfTime.draw(isEdited)
            outOfTime.save()
            assertWithMessage("edited: $isEdited").that(outOfTime.warning).isEqualTo(unavailable)

            for (answer in listOf(noPath, offline)) {
                for (paths in listOf(null, graph(start, bend))) {
                    val screen = Screen(this, paths)
                    screen.answerLine(answer)
                    screen.draw(isEdited)
                    screen.gate.complete(Unit)
                    screen.save()
                    assertWithMessage("edited: $isEdited, paths: $paths").that(screen.warning).isEqualTo(answer)
                }
            }
        }
    }

    @Test
    fun anEditedLineWithoutAPathIsToldOfOnceAndSavedAsDrawn() = runTest(testDispatcher) {
        val screen = Screen(this)
        screen.answerLine(noPath)
        screen.draw(isEdited = true)
        screen.maker.onAction(TrailMakerAction.OpenSaveDialog)
        screen.maker.onConfirmSave()
        assertThat(screen.maker.uiState.value.isSaving).isTrue()
        assertThat(screen.warning).isNull()

        screen.gate.complete(Unit)
        advanceUntilIdle()

        assertThat(screen.warning).isEqualTo(noPath)
        assertThat(screen.savedLine()).isNull()
        screen.act(TrailMakerAction.SaveWithoutPath)
        assertThat(screen.warning).isNull()
        assertThat(screen.savedLine()).isEqualTo(stroke.coordinates + beyond)
    }

    @Test
    fun pathsThatLandOnceTheHikerWasToldChangeNothing() = runTest(testDispatcher) {
        val screen = Screen(this, graph(start, bend, end))
        screen.draw(isEdited = true)
        screen.save()
        assertThat(screen.warning).isEqualTo(unavailable)

        screen.gate.complete(Unit)
        screen.act(TrailMakerAction.SaveWithoutPath)

        assertThat(screen.warning).isNull()
        assertThat(screen.savedLine()).isEqualTo(stroke.coordinates + beyond)
    }

    @Test
    fun aLineFlaggedSinceShowOnMapMakesTheNextSaveAsk() = runTest(testDispatcher) {
        val before = GeoCoordinate(46.99, 12.0)
        val screen = Screen(this)
        screen.router.handler = { ends, _ ->
            val snap = when (ends) {
                TrailLegEnds(before, start) -> noPath
                TrailLegEnds(start, end) -> offline
                else -> TrailLegSnap.Snapped
            }
            TrailLegRoute.straight(ends, snap)
        }
        screen.addStop(before)
        screen.addStop(start)
        screen.save()
        assertThat(screen.warning).isEqualTo(noPath)
        screen.act(TrailMakerAction.ShowLegsWithoutPath)

        screen.draw(isEdited = true)
        screen.gate.complete(Unit)
        advanceUntilIdle()
        screen.save()

        assertThat(screen.warning).isEqualTo(offline)
        assertThat(screen.savedLine()).isNull()
        screen.act(TrailMakerAction.SaveWithoutPath)
        assertThat(screen.savedLine()).isEqualTo(listOf(before) + stroke.coordinates + beyond)
    }

    @Test
    fun tryAgainKeepsTheLineAsDrawnAndOffersThePath() = runTest(testDispatcher) {
        val path = listOf(start, GeoCoordinate(47.005, 12.002), end)
        val screen = Screen(this)
        screen.draw(isEdited = true)
        screen.save()
        assertThat(screen.warning).isEqualTo(unavailable)
        screen.router.handler = { _, _ -> TrailLegRoute(path, distanceMeters = 1_200.0, snap = TrailLegSnap.Snapped) }

        screen.act(TrailMakerAction.RetryPathsAndSave)

        // Still as drawn, which follows no path: that is another reason, so it is told.
        assertThat(screen.warning).isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.ENDPOINT_OFF_NETWORK))
        val leg = requireNotNull(screen.overlays.overlay.value).legs.first()
        assertThat(leg.coordinates).isEqualTo(stroke.coordinates)
        assertThat(leg.alternatives.single().coordinates).isEqualTo(path)

        screen.act(TrailMakerAction.ShowLegsWithoutPath)
        requireNotNull(screen.overlays.interactionHandler).onChooseAlternative(legIndex = 0, alternativeIndex = 0)
        screen.save()
        assertThat(screen.warning).isNull()
        assertThat(screen.savedLine()).isEqualTo(path + beyond)
    }

    @Test
    fun aLegThatLosesItsPartOfTheLineIsToldOf() = runTest(testDispatcher) {
        val near = GeoCoordinate(47.0025, 12.003)
        val far = GeoCoordinate(47.0075, 12.003)
        val screen = Screen(this, graph(start, bend, end))
        screen.router.handler = { ends, _ ->
            TrailLegRoute.straight(ends, if (ends == TrailLegEnds(near, far)) noPath else TrailLegSnap.Snapped)
        }
        screen.draw(isEdited = false)
        screen.addStop(far, TrailLegEnds(start, end))
        screen.addStop(near, TrailLegEnds(start, far))
        screen.gate.complete(Unit)
        advanceUntilIdle()
        assertThat(screen.maker.uiState.value.worstLegSnap).isNull()

        val last = screen.drafts.currentStoredDraft.waypoints.last()
        assertThat(last.coordinate).isEqualTo(end)
        screen.act(TrailMakerAction.MoveStop(last.id, -2))
        screen.save()

        assertThat(screen.warning).isEqualTo(noPath)
    }

    @Test
    fun aLegThatGetsItsPartOfTheLineBackIsToldOf() = runTest(testDispatcher) {
        val near = GeoCoordinate(47.0025, 12.003)
        val far = GeoCoordinate(47.0075, 12.003)
        val screen = Screen(this)
        screen.draw(isEdited = false)
        screen.addStop(far, TrailLegEnds(start, end))
        screen.addStop(near, TrailLegEnds(start, far))
        screen.gate.complete(Unit)
        advanceUntilIdle()
        screen.act(TrailMakerAction.MoveStop(screen.drafts.currentStoredDraft.waypoints.last().id, -2))

        // The leg to the last stop had the whole line. Now it has the router's way instead.
        requireNotNull(screen.overlays.interactionHandler).onChooseAlternative(legIndex = 0, alternativeIndex = 0)
        screen.save()

        assertThat(screen.warning).isEqualTo(TrailLegSnap.Unmapped(TrailLegGap.ENDPOINT_OFF_NETWORK))
        val legs = requireNotNull(screen.overlays.overlay.value).legs
        assertThat(legs.map { bend in it.coordinates }).containsExactly(false, false, true).inOrder()
        assertThat(legs.last().alternatives).isNotEmpty()
    }

    private fun graph(vararg points: GeoCoordinate) = TrailGraph(
        nodes = points.mapIndexed { i, at -> TrailGraphNode(i + 1L, at.latitude, at.longitude) },
        edges = points.toList().zipWithNext().mapIndexed { i, (from, to) ->
            val meters = RouteGeometry.distanceMeters(from, to)
            TrailGraphEdge(TrailGraphEdgeId(42, i), i + 1L, i + 2L, meters, highway = "path")
        }
    )

    /** A Trail Maker of its own, whose lines wait for [paths] until [gate] opens. */
    private inner class Screen(private val scope: TestScope, paths: TrailGraph? = null) {
        val gate = CompletableDeferred<Unit>()
        val router = FakeTrailLegRouter()
        val drafts = FakeTrailDraftRepository()
        val overlays = TrailDraftOverlayState()
        private val hikes = FakeHikeRepository()
        val maker = TrailMakerViewModel(
            trailDraftRepository = drafts,
            hikeRepository = hikes,
            userSettingsRepository = FakeUserSettingsRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            trailLegRouter = router,
            trailGraphProvider = FakeTrailGraphProvider(assembledOverride = {
                gate.await()
                AssembledTrailGraph(paths, null, true)
            }),
            trailGraphCoverage = FakeTrailGraphCoverage(),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            stopPlaceSearchSource = FakeStopPlaceSearchSource(),
            trailStopGround = FakeTrailStopGround(),
            stopWords = EnglishTrailStopWords,
            locationFeed = FakeLocationFeed(),
            clock = TestClock(1_780_000_000_000L),
            mapClaimCoordinator = MapClaimCoordinator(),
            trailDraftOverlayState = overlays,
            draftWriteCoordinator = TrailDraftWriteCoordinator(CoroutineScope(SupervisorJob() + testDispatcher)),
            placeSources = dormantPlaceSources(),
            defaultDispatcher = testDispatcher
        )

        init {
            scope.advanceUntilIdle()
        }

        val warning get() = maker.uiState.value.savePathWarning

        /** What the router says to every leg of the line; the leg to the stop after it has a path. */
        fun answerLine(snap: TrailLegSnap) {
            router.handler = { ends, _ ->
                TrailLegRoute.straight(ends, if (ends.end == beyond) TrailLegSnap.Snapped else snap)
            }
        }

        fun draw(isEdited: Boolean) {
            maker.onAction(TrailMakerAction.ToggleDrawing)
            requireNotNull(overlays.interactionHandler).onStroke(stroke)
            maker.onAction(TrailMakerAction.ToggleDrawing)
            if (isEdited) addStop(beyond)
        }

        fun addStop(at: GeoCoordinate, legEnds: TrailLegEnds? = null) {
            requireNotNull(overlays.interactionHandler).onDropPin(at, legEnds)
            maker.onAction(TrailMakerAction.AddStopFromPlaceCard)
        }

        fun save() {
            maker.onAction(TrailMakerAction.OpenSaveDialog)
            maker.onConfirmSave()
            scope.advanceUntilIdle()
        }

        fun act(action: TrailMakerAction) {
            maker.onAction(action)
            scope.advanceUntilIdle()
        }

        suspend fun savedLine(): List<GeoCoordinate>? = hikes.hikes.first().singleOrNull()
            ?.let { hikes.observeHike(it.id).first() }?.route?.map { it.coordinate }
    }
}
