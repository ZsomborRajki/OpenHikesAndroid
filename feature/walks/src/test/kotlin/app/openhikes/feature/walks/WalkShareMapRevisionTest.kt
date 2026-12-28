package app.openhikes.feature.walks

import androidx.compose.ui.graphics.asAndroidBitmap
import app.cash.turbine.test
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WalkShareMapView
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeTrailMapPictureRenderer
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

    private fun editor() = mainDispatcherRule.createWalkShareViewModel(
        hikeId,
        "walk",
        repo,
        FakeUserSettingsRepository(),
        exporter,
        mapRenderer = maps
    )

    private fun moveRoute(north: Double) {
        repo.replaceRouteForTest(hikeId, sampleRoute().map { it.copy(latitude = it.latitude + north) })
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
