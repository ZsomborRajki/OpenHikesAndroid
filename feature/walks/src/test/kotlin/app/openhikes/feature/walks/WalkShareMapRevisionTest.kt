package app.openhikes.feature.walks

import androidx.compose.ui.graphics.asAndroidBitmap
import app.cash.turbine.test
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WalkShareMapView
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeTrailMapPictureRenderer
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkShareMapRevisionTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val hikeId = HikeId("trail")
    private val repo = seedWalkShareRepository(hikeId, "walk")
    private val maps = FakeTrailMapPictureRenderer().apply { drawsMaps = true }
    private val exporter = FakeWalkShareExporter()

    private var gate: CompletableDeferred<Unit>? = null
    private val worker = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val dispatcher = mainDispatcherRule.testDispatcher
            val pending = gate ?: return dispatcher.dispatch(context, block)
            pending.invokeOnCompletion { dispatcher.dispatch(context, block) }
        }
    }

    private fun editor(
        library: HikeRepository = repo,
        reader: WalkSharePhotoReader = WalkSharePhotoReader { _, _ -> null }
    ) = mainDispatcherRule.createWalkShareViewModel(
        hikeId,
        "walk",
        library,
        FakeUserSettingsRepository(),
        exporter,
        photoReader = reader,
        mapRenderer = maps,
        dispatcher = worker
    )

    private fun moveRoute(north: Double) {
        repo.replaceRouteForTest(hikeId, sampleRoute().map { it.copy(latitude = it.latitude + north) })
    }

    @Test
    fun anUnrelatedHikeWriteLeavesTheCardReady() = runTest {
        val editor = editor()
        editor.uiState.test {
            awaitItem()
            runCurrent()
            val before = expectMostRecentItem()
            val hike = checkNotNull(repo.observeHike(hikeId).first())
            repo.restoreHikeForTest(hike.copy(id = HikeId("other")))
            runCurrent()
            expectNoEvents()
            editor.onAction(WalkShareAction.ShareCard)
            runCurrent()
            val sent = checkNotNull(exporter.lastRequest)
            assertThat(sent.photo).isSameInstanceAs(before.picture!!.asAndroidBitmap())
            assertThat(sent.figures).isEqualTo(before.figures)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aReversionBeforeTheFirstWalkReadCannotPairTheIntermediateTitleWithTheOriginalWalk() = runTest {
        val original = checkNotNull(repo.observeWalkWithHike(hikeId, "walk").first())
        val hikes = MutableStateFlow(original.hike)
        val walks = MutableStateFlow(original.walk)
        val library = object : HikeRepository by repo {
            override fun observeHike(hikeId: HikeId) = hikes
            override fun observeWalk(walkId: String) = walks
        }
        val editor = editor(library)
        editor.uiState.test {
            awaitItem()
            runCurrent()
            val before = expectMostRecentItem()
            // The hike query captured H2. The walk query skips W2 entirely, so even a new
            // subscription sees W1 immediately. Hold back the hike query's return to H1.
            repo.renameHike(hikeId, "Intervening name")
            repo.seedWalkForTest(original.walk.copy(durationSeconds = 600.0))
            hikes.value = checkNotNull(repo.observeHike(hikeId).first())
            repo.restoreHikeForTest(original.hike)
            repo.seedWalkForTest(original.walk)
            runCurrent()
            editor.onAction(WalkShareAction.ShareCard)
            runCurrent()
            val sent = checkNotNull(exporter.lastRequest)
            assertThat(sent.figures).isEqualTo(before.figures)
            assertThat(sent.photo).isSameInstanceAs(before.picture!!.asAndroidBitmap())
            hikes.value = original.hike
            runCurrent()
            assertThat(editor.uiState.value.canShare).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aWalkRevertedDuringPreparationReleasesTheUpdatedCard() = runTest {
        val walk = checkNotNull(repo.observeWalk("walk").first())
        val editor = editor()
        editor.uiState.test {
            awaitItem()
            runCurrent()
            val before = expectMostRecentItem()
            val pending = CompletableDeferred<Unit>()
            gate = pending
            repo.renameHike(hikeId, "New name")
            repo.seedWalkForTest(walk.copy(durationSeconds = 600.0))
            runCurrent()
            val preparing = expectMostRecentItem()
            assertThat(preparing.picture).isNull()
            assertThat(preparing.figures).isNull()
            repo.seedWalkForTest(walk)
            runCurrent()
            assertThat(editor.uiState.value.canShare).isFalse()
            pending.complete(Unit)
            runCurrent()
            assertThat(editor.uiState.value.canShare).isTrue()
            editor.onAction(WalkShareAction.ShareCard)
            runCurrent()
            val sent = checkNotNull(exporter.lastRequest)
            assertThat(sent.figures.title).isEqualTo("New name")
            assertThat(sent.figures.activeSeconds).isEqualTo(walk.durationSeconds)
            assertThat(sent.photo).isSameInstanceAs(before.picture!!.asAndroidBitmap())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aChangedWalkWaitsForItsReplacementProfileEvenWhenTheEarlierMapHadNoHighlights() = runTest {
        val walk = checkNotNull(repo.observeWalk("walk").first()).copy(routeRevision = "older")
        repo.seedWalkForTest(walk)
        val editor = editor()
        editor.uiState.test {
            awaitItem()
            runCurrent()
            val before = expectMostRecentItem()
            assertThat(before.mapTrack.walked).isEmpty()
            val pending = CompletableDeferred<Unit>()
            gate = pending
            repo.seedWalkForTest(walk.copy(durationSeconds = 900.0))
            moveRoute(1.0)
            repo.renameHike(hikeId, "Upper Ridge")
            runCurrent()
            editor.onAction(WalkShareAction.ShareCard)
            runCurrent()
            assertThat(exporter.lastRequest).isNull()
            assertThat(editor.uiState.value.canShare).isFalse()

            pending.complete(Unit)
            runCurrent()
            val after = expectMostRecentItem()
            assertThat(after.mapTrack.lines).isNotEqualTo(before.mapTrack.lines)
            editor.onAction(WalkShareAction.ShareCard)
            runCurrent()
            val sent = checkNotNull(exporter.lastRequest)
            assertThat(sent.figures.title).isEqualTo("Upper Ridge")
            assertThat(sent.figures.activeSeconds).isEqualTo(900.0)
            assertThat(sent.photo).isSameInstanceAs(after.picture!!.asAndroidBitmap())
            assertThat(sent.photo).isNotSameInstanceAs(before.picture!!.asAndroidBitmap())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aTitleEditKeepsTheMapButWaitsForFiguresFromTheSameUpdate() = runTest {
        val walk = checkNotNull(repo.observeWalk("walk").first())
        val editor = editor()
        editor.uiState.test {
            awaitItem()
            runCurrent()
            val before = expectMostRecentItem()
            val pending = CompletableDeferred<Unit>()
            gate = pending
            repo.renameHike(hikeId, "New name")
            repo.seedWalkForTest(walk.copy(durationSeconds = 600.0))
            runCurrent()
            editor.onAction(WalkShareAction.ShareCard)
            runCurrent()
            assertThat(exporter.lastRequest).isNull()
            assertThat(editor.uiState.value.canShare).isFalse()

            pending.complete(Unit)
            runCurrent()
            editor.onAction(WalkShareAction.ShareCard)
            runCurrent()
            val sent = checkNotNull(exporter.lastRequest)
            assertThat(sent.figures.title).isEqualTo("New name")
            assertThat(sent.figures.activeSeconds).isEqualTo(600.0)
            assertThat(sent.photo).isSameInstanceAs(before.picture!!.asAndroidBitmap())
            assertThat(maps.requests).hasSize(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun redrawingTheMapAfterAPhotoFailsKeepsTheErrorUntilDismissed() = runTest {
        val pending = CompletableDeferred<Unit>()
        val editor = editor(
            reader = WalkSharePhotoReader { _, _ ->
                pending.await()
                null
            }
        )
        editor.uiState.test {
            awaitItem()
            runCurrent()
            val before = expectMostRecentItem()
            editor.onAction(WalkShareAction.SelectLibraryPhoto("content://photo"))
            runCurrent()
            moveRoute(1.0)
            runCurrent()
            assertThat(maps.requests).hasSize(1)
            pending.complete(Unit)
            runCurrent()
            val after = expectMostRecentItem()
            assertThat(after.picture).isNotSameInstanceAs(before.picture)
            assertThat(after.canShare).isTrue()
            assertThat(after.photoLoadFailed).isTrue()
            editor.onAction(WalkShareAction.DismissPhotoLoadError)
            runCurrent()
            assertThat(expectMostRecentItem().photoLoadFailed).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun shareWaitsForTheLatestRouteEvenWhenItChangesAgainDuringDrawing() = runTest {
        val editor = editor()
        editor.uiState.test {
            awaitItem()
            runCurrent()
            val original = expectMostRecentItem()
            assertThat(original.mapTrack.walked).isNotEmpty()
            val gate = CompletableDeferred<Unit>()
            maps.gate = gate
            moveRoute(1.0)
            runCurrent()
            val moved = expectMostRecentItem()
            assertThat(moved.mapTrack.lines).isNotEqualTo(original.mapTrack.lines)
            assertThat(moved.mapTrack.walked).isEmpty()
            assertThat(moved.picture).isNull()
            assertThat(moved.canShare).isFalse()
            editor.onAction(WalkShareAction.ShareCard)
            runCurrent()
            assertThat(exporter.lastRequest).isNull()

            moveRoute(2.0)
            runCurrent()
            assertThat(maps.cancellations).isEqualTo(1)
            assertThat(expectMostRecentItem().canShare).isFalse()
            gate.complete(Unit)
            runCurrent()
            val latest = expectMostRecentItem()
            assertThat(latest.canShare).isTrue()
            val expectedView = WalkShareMapView.around(latest.mapTrack, latest.layout.format)
            assertThat(maps.requests.last().view).isEqualTo(expectedView)
            editor.onAction(WalkShareAction.ShareCard)
            runCurrent()
            val sent = checkNotNull(exporter.lastRequest)
            assertThat(sent.photo).isNotSameInstanceAs(original.picture!!.asAndroidBitmap())
            assertThat(sent.photo).isSameInstanceAs(latest.picture!!.asAndroidBitmap())
            assertThat(sent.figures).isEqualTo(latest.figures)
            assertThat(sent.shape.walked).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aChangedHighlightReusesTheGroundButReplacesTheLine() = runTest {
        val editor = editor()
        editor.uiState.test {
            awaitItem()
            runCurrent()
            val before = expectMostRecentItem()
            val walk = checkNotNull(repo.observeWalk("walk").first())
            repo.seedWalkForTest(walk.copy(coveredIntervals = listOf(0.0, walk.distanceMeters / 2)))
            runCurrent()
            val after = expectMostRecentItem()
            assertThat(after.mapTrack.lines).isEqualTo(before.mapTrack.lines)
            assertThat(after.mapTrack.walked).isNotEqualTo(before.mapTrack.walked)
            assertThat(after.picture).isNotSameInstanceAs(before.picture)
            assertThat(after.canShare).isTrue()
            assertThat(maps.requests).hasSize(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aChosenPhotoSurvivesARouteReplacement() = runTest {
        val editor = editor()
        editor.uiState.test {
            awaitItem()
            runCurrent()
            editor.onAction(WalkShareAction.SelectLibraryBytes(sampleJpegBytes()))
            runCurrent()
            val photo = expectMostRecentItem()
            assertThat(photo.pictureSource).isEqualTo(WalkSharePictureSource.Library)
            moveRoute(1.0)
            runCurrent()
            val after = expectMostRecentItem()
            assertThat(after.mapTrack.walked).isEmpty()
            assertThat(after.picture).isSameInstanceAs(photo.picture)
            assertThat(maps.requests).hasSize(1)
            editor.onAction(WalkShareAction.ShareCard)
            runCurrent()
            assertThat(exporter.lastRequest?.photo).isSameInstanceAs(photo.picture!!.asAndroidBitmap())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
