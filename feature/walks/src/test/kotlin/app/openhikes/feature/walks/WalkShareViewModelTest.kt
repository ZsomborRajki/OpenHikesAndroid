package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.cash.turbine.test
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareStep
import app.openhikes.core.model.WalkShareVector
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalkShareViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val canvasSize = WalkShareSize(width = 400.0, height = 800.0)
    private val boxSize = WalkShareSize(width = 100.0, height = 60.0)

    @Test
    fun offersWalkPhotosFirstExcludesPlaceOnlyAndCommonsAndOpensEditor() = runTest {
        val walkStart = 1_800_000_000_000L
        val hikeId = HikeId("h1")
        val earlierPhoto = HikePhoto(id = "earlier", hikeId = hikeId, capturedAtEpochMillis = walkStart - 86_400_000L)
        val walkPhoto = HikePhoto(id = "walk-photo", hikeId = hikeId, capturedAtEpochMillis = walkStart + 600_000L)
        val placeOnly = HikePhoto(
            id = "place-only",
            hikeId = hikeId,
            capturedAtEpochMillis = walkStart + 700_000L,
            isPlaceOnly = true
        )
        val commonsPhoto = HikePhoto(
            id = "commons",
            hikeId = hikeId,
            capturedAtEpochMillis = walkStart + 800_000L,
            license = HikePhotoLicense(name = "CC BY-SA 4.0", sourceUrl = "https://commons.wikimedia.org/File:A.jpg")
        )
        val repo = seedRepository(
            hikeId = hikeId,
            walkId = "w1",
            photos = listOf(earlierPhoto, walkPhoto, placeOnly, commonsPhoto),
            walkStart = walkStart
        ).apply { putPhotoBytesForTest(walkPhoto.id, sampleJpegBytes()) }
        val viewModel = createViewModel(hikeId, "w1", repo, FakeUserSettingsRepository(), FakeWalkShareExporter())

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val ready = expectMostRecentItem()
            assertThat(ready.isRouteReady).isTrue()
            assertThat(ready.offeredPhotos.map { it.id }).containsExactly("walk-photo", "earlier").inOrder()
            assertThat(ready.shape.walked).isNotEmpty()
            assertThat(ready.figures?.ascentMeters).isNotNull()

            viewModel.onAction(WalkShareAction.SelectHikePhoto(walkPhoto))
            advanceUntilIdle()
            val editing = expectMostRecentItem()
            assertThat(editing.stage).isEqualTo(WalkShareStage.EDITOR)
            assertThat(editing.editorPhoto).isNotNull()
            assertThat(editing.editorPhotoSize.width).isEqualTo(400.0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun routeChangedWalkWithholdsClimbAndWalkedStretches() = runTest {
        val hikeId = HikeId("h2")
        val repo = seedRepository(
            hikeId = hikeId,
            walkId = "w-old",
            routeRevisionOverride = "stale-revision",
            endReason = TrailWalkEndReason.ROUTE_CHANGED
        )
        val viewModel = createViewModel(hikeId, "w-old", repo, FakeUserSettingsRepository(), FakeWalkShareExporter())

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.isRouteReady).isTrue()
            assertThat(state.shape.trail).isNotEmpty()
            assertThat(state.shape.walked).isEmpty()
            assertThat(state.figures?.ascentMeters).isNull()
            assertThat(state.figures?.descentMeters).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun layoutEditsPersistAcrossCardsAndAccessibilityStepsClampToEdges() = runTest {
        val hikeId = HikeId("h3")
        val repo = seedRepository(hikeId = hikeId, walkId = "w3")
        val settingsRepo = FakeUserSettingsRepository()
        val first = createViewModel(hikeId, "w3", repo, settingsRepo, FakeWalkShareExporter())

        first.uiState.test {
            awaitItem()
            advanceUntilIdle()
            first.onAction(WalkShareAction.SelectLibraryBytes(sampleJpegBytes()))
            first.onAction(WalkShareAction.SetCanvasSize(canvasSize))
            advanceUntilIdle()
            applyCustomLayoutEdits(first)
            advanceUntilIdle()

            val updated = expectMostRecentItem()
            val grownHalfWidth = boxSize.width * WalkShareLayout.SCALE_STEP / 2.0
            assertThat(updated.layout.route.scale).isEqualTo(WalkShareLayout.SCALE_STEP)
            assertThat(updated.layout.route.center.x * canvasSize.width)
                .isWithin(1e-6).of(canvasSize.width - grownHalfWidth)
            assertThat(updated.photoFrame.zoom).isEqualTo(WalkSharePhotoFrame.MIN_ZOOM)
            assertThat(updated.announcementEvent).isNotNull()

            first.onAction(WalkShareAction.StepWidget(WalkShareWidget.STATS, WalkShareStep.DOWN, boxSize))
            first.onAction(WalkShareAction.CenterWidget(WalkShareWidget.STATS, boxSize))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().layout.stats.center.x).isWithin(1e-6).of(0.5)

            first.onAction(WalkShareAction.BackToPicker)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().stage).isEqualTo(WalkShareStage.PICKER)
            cancelAndIgnoreRemainingEvents()
        }

        val second = createViewModel(hikeId, "w3", repo, settingsRepo, FakeWalkShareExporter())
        second.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val restored = expectMostRecentItem()
            assertThat(restored.layout.statsStyle).isEqualTo(WalkShareBoxStyle.BARE)
            assertThat(restored.layout.routeStyle).isEqualTo(WalkShareBoxStyle.CARD)
            assertThat(restored.layout.lineColor).isEqualTo(WalkShareLineColor.TRAIL)
            assertThat(restored.layout.shownStats).doesNotContain(WalkShareStat.SPEED)
            assertThat(restored.layout.route.scale).isEqualTo(WalkShareLayout.SCALE_STEP)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun shareCardExportsAndSurfacesErrorsCleanly() = runTest {
        val hikeId = HikeId("h4")
        val repo = seedRepository(hikeId = hikeId, walkId = "w4")
        val exporter = FakeWalkShareExporter()
        val viewModel = createViewModel(hikeId, "w4", repo, FakeUserSettingsRepository(), exporter)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onAction(WalkShareAction.SelectLibraryBytes(byteArrayOf(1, 2, 3)))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().photoLoadFailed).isTrue()
            viewModel.onAction(WalkShareAction.DismissPhotoLoadError)

            viewModel.onAction(WalkShareAction.SelectLibraryBytes(sampleJpegBytes()))
            viewModel.onAction(WalkShareAction.SetCanvasSize(canvasSize))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().canShare).isTrue()

            viewModel.onAction(WalkShareAction.ShareCard)
            advanceUntilIdle()
            val shared = expectMostRecentItem()
            assertThat(shared.pendingSharePhoto?.displayName).isEqualTo("Ridge Loop-2027-01-15.jpeg")
            viewModel.onAction(WalkShareAction.ConsumeSharePhoto)

            exporter.nextFailure = IOException("Disk full")
            viewModel.onAction(WalkShareAction.ShareCard)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().exportFailed).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun applyCustomLayoutEdits(viewModel: WalkShareViewModel) {
        viewModel.onAction(WalkShareAction.PlaceWidget(WalkShareWidget.ROUTE, WalkSharePoint(350.0, 400.0)))
        viewModel.onAction(WalkShareAction.RescaleWidget(WalkShareWidget.ROUTE, larger = true, boxSize = boxSize))
        viewModel.onAction(WalkShareAction.SetBoxStyle(WalkShareWidget.STATS, WalkShareBoxStyle.BARE))
        viewModel.onAction(WalkShareAction.SetBoxStyle(WalkShareWidget.ROUTE, WalkShareBoxStyle.CARD))
        viewModel.onAction(WalkShareAction.SetLineColor(WalkShareLineColor.TRAIL))
        viewModel.onAction(WalkShareAction.ToggleStat(WalkShareStat.SPEED))
        viewModel.onAction(
            WalkShareAction.SetPhotoFrame(
                WalkSharePhotoFrame(zoom = 0.1, offset = WalkShareVector(3.0, -3.0))
            )
        )
    }

    private fun seedRepository(
        hikeId: HikeId,
        walkId: String,
        photos: List<HikePhoto> = emptyList(),
        walkStart: Long = 1_800_000_000_000L,
        routeRevisionOverride: String? = null,
        endReason: TrailWalkEndReason = TrailWalkEndReason.REACHED_END
    ): FakeHikeRepository {
        val route = sampleRoute()
        val distance = RouteGeometry.routeLengthMeters(route)
        val hike = Hike(
            id = hikeId,
            title = "Ridge Loop",
            distanceMeters = distance,
            dateEpochMillis = walkStart,
            route = route,
            photos = photos
        )
        val walk = HikeWalk(
            id = walkId,
            hikeId = hikeId,
            startedAtEpochMillis = walkStart,
            endedAtEpochMillis = walkStart + 3_600_000L,
            distanceMeters = distance / 2.0,
            durationSeconds = 1_800.0,
            coveredIntervals = listOf(0.0, distance / 2.0),
            furthestDistanceMeters = distance / 2.0,
            routeDistanceMeters = distance,
            endReason = endReason,
            routeRevision = routeRevisionOverride ?: TrailWalkRecord.routeRevision(route)
        )
        return FakeHikeRepository(listOf(hike)).apply { seedWalkForTest(walk) }
    }

    private fun createViewModel(
        hikeId: HikeId,
        walkId: String,
        repo: FakeHikeRepository,
        settingsRepo: FakeUserSettingsRepository,
        exporter: WalkShareCardExporter
    ): WalkShareViewModel = WalkShareViewModel(
        rawHikeId = hikeId.value,
        walkId = walkId,
        hikeRepository = repo,
        userSettingsRepository = settingsRepo,
        cardExporter = exporter,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )

    private fun sampleRoute(): List<RouteCoordinate> = (0..6).map { index ->
        RouteCoordinate(
            latitude = 47.7180 + index * 0.001,
            longitude = 12.8300 + index * 0.001,
            elevationMeters = 520.0 + index * 20.0,
            timestampEpochMillis = index * 300_000L
        )
    }

    private fun sampleJpegBytes(): ByteArray {
        val bitmap = createBitmap(400, 300, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.rgb(40, 120, 90))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private class FakeWalkShareExporter : WalkShareCardExporter {
        var nextFailure: Throwable? = null

        override suspend fun export(request: WalkShareExportRequest): Result<PreparedSharePhoto> {
            nextFailure?.let {
                nextFailure = null
                return Result.failure(it)
            }
            return Result.success(
                PreparedSharePhoto(
                    file = File("/tmp/walk-share.jpeg"),
                    displayName = "${request.figures.title}-2027-01-15.jpeg"
                )
            )
        }
    }
}
