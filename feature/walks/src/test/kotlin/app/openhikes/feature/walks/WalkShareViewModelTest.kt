package app.openhikes.feature.walks

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.graphics.createBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkShareLineColor
import app.openhikes.core.model.WalkShareMapCredit
import app.openhikes.core.model.WalkShareMapLook
import app.openhikes.core.model.WalkSharePhotoFrame
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.WalkShareStep
import app.openhikes.core.model.WalkShareVector
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeTrailMapPictureRenderer
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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

    /** A story card as a phone's editor draws it. */
    private val canvasSize = WalkShareSize(width = 360.0, height = 640.0)
    private val boxSize = WalkShareSize(width = 100.0, height = 60.0)

    @Test
    fun opensStraightOnTheWalksFirstPhotoAndOffersWalkPhotosFirst() = runTest {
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
        val exporter = FakeWalkShareExporter()
        val viewModel = createViewModel(hikeId, "w1", repo, FakeUserSettingsRepository(), exporter)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val opened = expectMostRecentItem()
            assertThat(opened.offeredPhotos.map { it.id }).containsExactly("walk-photo", "earlier").inOrder()
            assertThat(opened.shape.walked).isNotEmpty()
            assertThat(opened.figures?.ascentMeters).isNotNull()
            assertThat(opened.pictureSource).isEqualTo(WalkSharePictureSource.Photo("walk-photo"))
            assertThat(opened.picture).isNotNull()
            assertThat(opened.pictureSize.width).isEqualTo(400.0)
            assertThat(opened.isMapPicture).isFalse()
            assertThat(opened.isRouteShown).isTrue()
            assertThat(opened.canShare).isTrue()
            // The trail has heights, so the profile is offered, the walked half marked on it.
            assertThat(opened.availableBoxes).contains(WalkShareWidget.ELEVATION)
            assertThat(opened.elevation.walked.single().endInclusive).isWithin(1e-6).of(0.5)
            // The photo's brightness was read off the main thread, for the figures' backing.
            assertThat(opened.ground).isNotNull()

            viewModel.onAction(WalkShareAction.ShareCard)
            advanceUntilIdle()
            assertThat(exporter.lastRequest?.elevation).isEqualTo(opened.elevation)
            assertThat(exporter.lastRequest?.ground).isEqualTo(opened.ground)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aTrailWithoutHeightsOffersNoProfile() = runTest {
        val hikeId = HikeId("h-flat")
        val route = sampleRoute().map { it.copy(elevationMeters = null) }
        val repo = seedRepository(hikeId = hikeId, walkId = "w-flat", route = route)
        val viewModel = createViewModel(hikeId, "w-flat", repo, FakeUserSettingsRepository(), FakeWalkShareExporter())

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val opened = expectMostRecentItem()
            assertThat(opened.elevation.isEmpty).isTrue()
            assertThat(opened.availableBoxes).doesNotContain(WalkShareWidget.ELEVATION)
            assertThat(opened.isShown(WalkShareWidget.ELEVATION)).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun hidingABoxShowingTheDateAndResettingAreRemembered() = runTest {
        val hikeId = HikeId("h-hide")
        val repo = seedRepository(hikeId = hikeId, walkId = "w-hide")
        val settings = FakeUserSettingsRepository()
        val viewModel = createViewModel(hikeId, "w-hide", repo, settings, FakeWalkShareExporter())

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.SelectWidget(WalkShareWidget.STATS))
            viewModel.onAction(WalkShareAction.SetBoxHidden(WalkShareWidget.STATS, hidden = true))
            viewModel.onAction(WalkShareAction.SetBoxHidden(WalkShareWidget.ELEVATION, hidden = false))
            viewModel.onAction(WalkShareAction.SetShowsDate(false))
            advanceUntilIdle()
            val edited = expectMostRecentItem()
            assertThat(edited.selectedWidget).isNull()
            assertThat(edited.layout.hidden).containsExactly(WalkShareWidget.STATS)
            assertThat(edited.layout.showsDate).isFalse()
            assertThat(settings.currentSettings.walkShareLayout.hidden).containsExactly(WalkShareWidget.STATS)

            viewModel.onAction(WalkShareAction.ResetLayout)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().layout)
                .isEqualTo(WalkShareLayout.Standard.copy(format = edited.layout.format))
            assertThat(settings.currentSettings.walkShareLayout.showsDate).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aHikeWithNoPhotosOpensOnTheTrailsMapInTheCardsShape() = runTest {
        val hikeId = HikeId("h-map")
        val repo = seedRepository(hikeId = hikeId, walkId = "w-map")
        val viewModel = createViewModel(hikeId, "w-map", repo, FakeUserSettingsRepository(), FakeWalkShareExporter())

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val opened = expectMostRecentItem()
            assertThat(opened.pictureSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(opened.mapFormat).isEqualTo(WalkShareFormat.STORY)
            assertThat(opened.pictureSize).isEqualTo(WalkShareSize(1080.0, 1920.0))
            assertThat(opened.isRouteShown).isFalse()
            assertThat(opened.canFramePicture).isFalse()
            assertThat(opened.canShare).isTrue()
            assertThat(opened.photoLoadFailed).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aFirstPhotoThatCannotBeOpenedFallsBackToTheMapWithoutAnError() = runTest {
        val hikeId = HikeId("h-missing")
        val photo = HikePhoto(id = "gone", hikeId = hikeId, capturedAtEpochMillis = 1_800_000_600_000L)
        val repo = seedRepository(hikeId = hikeId, walkId = "w-missing", photos = listOf(photo))
        val viewModel =
            createViewModel(hikeId, "w-missing", repo, FakeUserSettingsRepository(), FakeWalkShareExporter())

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val opened = expectMostRecentItem()
            assertThat(opened.pictureSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(opened.photoLoadFailed).isFalse()

            viewModel.onAction(WalkShareAction.SelectHikePhoto(photo))
            advanceUntilIdle()
            val failed = expectMostRecentItem()
            assertThat(failed.photoLoadFailed).isTrue()
            assertThat(failed.pictureSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(failed.picture).isNotNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun changingTheShapeRedrawsTheMapToItAndIsRemembered() = runTest {
        val hikeId = HikeId("h-shape")
        val repo = seedRepository(hikeId = hikeId, walkId = "w-shape")
        val settingsRepo = FakeUserSettingsRepository()
        val viewModel = createViewModel(hikeId, "w-shape", repo, settingsRepo, FakeWalkShareExporter())

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.SelectWidget(WalkShareWidget.STATS))
            viewModel.onAction(WalkShareAction.SetFormat(WalkShareFormat.SQUARE))
            advanceUntilIdle()
            val square = expectMostRecentItem()
            assertThat(square.layout.format).isEqualTo(WalkShareFormat.SQUARE)
            assertThat(square.mapFormat).isEqualTo(WalkShareFormat.SQUARE)
            assertThat(square.pictureSize).isEqualTo(WalkShareSize(1080.0, 1080.0))
            assertThat(square.selectedWidget).isEqualTo(WalkShareWidget.STATS)
            assertThat(square.canShare).isTrue()

            viewModel.onAction(WalkShareAction.SelectLibraryBytes(sampleJpegBytes()))
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.SetFormat(WalkShareFormat.PORTRAIT))
            advanceUntilIdle()
            val photoCard = expectMostRecentItem()
            assertThat(photoCard.pictureSource).isEqualTo(WalkSharePictureSource.Library)
            assertThat(photoCard.mapFormat).isNull()
            assertThat(photoCard.layout.format).isEqualTo(WalkShareFormat.PORTRAIT)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(settingsRepo.userSettings.first().walkShareLayout.format).isEqualTo(WalkShareFormat.PORTRAIT)
    }

    @Test
    fun aMapDrawnForAnotherShapeIsNotSent() {
        val onStoryMap = WalkShareUiState(
            hikeId = HikeId("h"),
            walkId = "w",
            picture = ImageBitmap(1, 1),
            mapFormat = WalkShareFormat.STORY,
            figures = sampleFigures(),
            layout = WalkShareLayout.Standard.copy(format = WalkShareFormat.SQUARE)
        )

        assertThat(onStoryMap.canShare).isFalse()
        assertThat(onStoryMap.copy(layout = WalkShareLayout.Standard).canShare).isTrue()
    }

    @Test
    fun aRealMapIsDrawnUnderTheLineAndItsCreditGoesWithTheCard() = runTest {
        val hikeId = HikeId("h-real")
        val repo = seedRepository(hikeId = hikeId, walkId = "w-real")
        val maps = FakeTrailMapPictureRenderer().apply { drawsMaps = true }
        val exporter = FakeWalkShareExporter()
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OPENHIKES_DARK))
        val viewModel = createViewModel(hikeId, "w-real", repo, settings, exporter, mapRenderer = maps)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val opened = expectMostRecentItem()
            assertThat(opened.pictureSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(opened.mapCredit).isEqualTo(WalkShareMapCredit.text)
            assertThat(opened.pictureSize).isEqualTo(WalkShareSize(1080.0, 1920.0))
            // A corner far from the trail is the map's own ground, in the hiker's dark look.
            val corner = opened.picture!!.asAndroidBitmap().getPixel(2, 1917)
            val dark = FakeTrailMapPictureRenderer.DARK_GROUND
            assertThat(abs(Color.red(corner) - Color.red(dark))).isAtMost(8)
            assertThat(abs(Color.green(corner) - Color.green(dark))).isAtMost(8)
            assertThat(abs(Color.blue(corner) - Color.blue(dark))).isAtMost(8)
            val request = maps.requests.single()
            assertThat(request.look).isEqualTo(WalkShareMapLook.DARK)
            assertThat(request.pixelWidth to request.pixelHeight).isEqualTo(1080 to 1920)

            viewModel.onAction(WalkShareAction.ShareCard)
            advanceUntilIdle()
            assertThat(exporter.lastRequest?.mapCredit).isEqualTo(WalkShareMapCredit.text)
            assertThat(exporter.lastRequest?.showsRoute).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun withNoMapInTimeTheCardSettlesForTheLineWithoutAnError() = runTest {
        val hikeId = HikeId("h-slow")
        val repo = seedRepository(hikeId = hikeId, walkId = "w-slow")
        val maps = FakeTrailMapPictureRenderer().apply {
            drawsMaps = true
            neverAnswers = true
        }
        val viewModel = createViewModel(
            hikeId,
            "w-slow",
            repo,
            FakeUserSettingsRepository(),
            FakeWalkShareExporter(),
            mapRenderer = maps
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val opened = expectMostRecentItem()
            assertThat(opened.pictureSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(opened.picture).isNotNull()
            assertThat(opened.mapCredit).isNull()
            assertThat(opened.photoLoadFailed).isFalse()
            assertThat(opened.canShare).isTrue()
            assertThat(maps.cancellations).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aMapIsDrawnOncePerShapeWhileTheEditorIsOpen() = runTest {
        val hikeId = HikeId("h-once")
        val repo = seedRepository(hikeId = hikeId, walkId = "w-once")
        val maps = FakeTrailMapPictureRenderer().apply { drawsMaps = true }
        val viewModel = createViewModel(
            hikeId,
            "w-once",
            repo,
            FakeUserSettingsRepository(),
            FakeWalkShareExporter(),
            mapRenderer = maps
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertThat(maps.requests).hasSize(1)

            // A photograph and back, and a box moved and restyled: the same map, not drawn again.
            viewModel.onAction(WalkShareAction.SelectLibraryBytes(sampleJpegBytes()))
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.ShowMap)
            viewModel.onAction(WalkShareAction.SetBoxStyle(WalkShareWidget.STATS, WalkShareBoxStyle.BARE))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().mapCredit).isEqualTo(WalkShareMapCredit.text)
            assertThat(maps.requests).hasSize(1)

            // A new shape needs a map of its own; going back to the first does not.
            viewModel.onAction(WalkShareAction.SetFormat(WalkShareFormat.SQUARE))
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.SetFormat(WalkShareFormat.STORY))
            advanceUntilIdle()
            assertThat(maps.requests.map { it.pixelHeight }).containsExactly(1920, 1080).inOrder()
            assertThat(expectMostRecentItem().pictureSize).isEqualTo(WalkShareSize(1080.0, 1920.0))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun leavingTheEditorCancelsAMapBeingDrawn() = runTest {
        val hikeId = HikeId("h-leave")
        val repo = seedRepository(hikeId = hikeId, walkId = "w-leave")
        val maps = FakeTrailMapPictureRenderer().apply {
            drawsMaps = true
            gate = CompletableDeferred()
        }
        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = createViewModel(
                    hikeId,
                    "w-leave",
                    repo,
                    FakeUserSettingsRepository(),
                    FakeWalkShareExporter(),
                    mapRenderer = maps
                ) as T
            }
        )[WalkShareViewModel::class.java]

        viewModel.uiState.test {
            awaitItem()
            // Within the time limit: the map is still being drawn when the hiker leaves.
            runCurrent()
            assertThat(maps.requests).hasSize(1)
            assertThat(maps.cancellations).isEqualTo(0)
            assertThat(expectMostRecentItem().picture).isNull()
            cancelAndIgnoreRemainingEvents()
        }
        store.clear()
        runCurrent()
        assertThat(maps.cancellations).isEqualTo(1)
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
    fun layoutEditsPersistAcrossCardsAndAccessibilityStepsStayOnTheCard() = runTest {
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
            assertThat(updated.layout.route.scale).isEqualTo(WalkShareLayout.SCALE_STEP)
            assertThat(updated.layout.route.center).isEqualTo(WalkSharePoint(1.0, 0.0))
            assertThat(updated.layout.stats.center).isEqualTo(WalkSharePoint(0.0, 0.5))
            assertThat(updated.photoFrame.zoom).isEqualTo(WalkSharePhotoFrame.MIN_ZOOM)
            assertThat(updated.announcementEvent).isNotNull()

            first.onAction(WalkShareAction.StepWidget(WalkShareWidget.STATS, WalkShareStep.DOWN, boxSize))
            first.onAction(WalkShareAction.CenterWidget(WalkShareWidget.STATS, boxSize))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().layout.stats.center.x).isWithin(1e-6).of(0.5)
            cancelAndIgnoreRemainingEvents()
        }

        val second = createViewModel(hikeId, "w3", repo, settingsRepo, FakeWalkShareExporter())
        second.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val restored = expectMostRecentItem()
            assertThat(restored.layout.statsStyle).isEqualTo(WalkShareBoxStyle.CARD)
            assertThat(restored.layout.routeStyle).isEqualTo(WalkShareBoxStyle.CARD)
            assertThat(restored.layout.lineColor).isEqualTo(WalkShareLineColor.BLACK)
            assertThat(restored.layout.shownStats).doesNotContain(WalkShareStat.SPEED)
            assertThat(restored.layout.route.scale).isEqualTo(WalkShareLayout.SCALE_STEP)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aCardOnTheMapExportsWithoutTheRouteBoxAndSurfacesErrorsCleanly() = runTest {
        val hikeId = HikeId("h4")
        val repo = seedRepository(hikeId = hikeId, walkId = "w4")
        val exporter = FakeWalkShareExporter()
        val viewModel = createViewModel(hikeId, "w4", repo, FakeUserSettingsRepository(), exporter)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().canShare).isTrue()

            viewModel.onAction(WalkShareAction.ShareCard)
            advanceUntilIdle()
            val shared = expectMostRecentItem()
            assertThat(shared.pendingSharePhoto?.displayName).isEqualTo("Ridge Loop-2027-01-15.jpeg")
            assertThat(exporter.lastRequest?.showsRoute).isFalse()
            assertThat(exporter.lastRequest?.photo?.height).isEqualTo(1920)
            viewModel.onAction(WalkShareAction.ConsumeSharePhoto)

            viewModel.onAction(WalkShareAction.SelectLibraryBytes(byteArrayOf(1, 2, 3)))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().photoLoadFailed).isTrue()
            viewModel.onAction(WalkShareAction.DismissPhotoLoadError)

            viewModel.onAction(WalkShareAction.SelectLibraryBytes(sampleJpegBytes()))
            advanceUntilIdle()
            exporter.nextFailure = IOException("Disk full")
            viewModel.onAction(WalkShareAction.ShareCard)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().exportFailed).isTrue()
            assertThat(exporter.lastRequest?.showsRoute).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aPictureLandingMidExportStillDeliversTheShareTheHikerTapped() = runTest {
        val hikeId = HikeId("h5")
        val repo = seedRepository(hikeId = hikeId, walkId = "w5")
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var bitmapWasRecycledMidExport: Boolean? = null
        var exportedBitmap: Bitmap? = null
        val gatedExporter = object : WalkShareCardExporter {
            override suspend fun export(request: WalkShareExportRequest): Result<PreparedSharePhoto> {
                exportedBitmap = request.photo
                started.complete(Unit)
                withContext(NonCancellable) { release.await() }
                bitmapWasRecycledMidExport = request.photo.isRecycled
                return Result.success(PreparedSharePhoto(File("/tmp/tapped.jpeg"), "Tapped.jpeg", "image/jpeg"))
            }
        }
        val viewModel = createViewModel(hikeId, "w5", repo, FakeUserSettingsRepository(), gatedExporter)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            viewModel.onAction(WalkShareAction.ShareCard)
            started.await()
            viewModel.onAction(WalkShareAction.SelectLibraryBytes(sampleJpegBytes()))
            advanceUntilIdle()
            assertThat(exportedBitmap?.isRecycled).isFalse()
            // The new picture is on the card, and the share already tapped is still on its way.
            val landed = expectMostRecentItem()
            assertThat(landed.pictureSource).isEqualTo(WalkSharePictureSource.Library)
            assertThat(landed.isExporting).isTrue()

            release.complete(Unit)
            advanceUntilIdle()
            val afterChoice = expectMostRecentItem()
            assertThat(bitmapWasRecycledMidExport).isFalse()
            assertThat(exportedBitmap?.isRecycled).isTrue()
            assertThat(afterChoice.pictureSource).isEqualTo(WalkSharePictureSource.Library)
            assertThat(afterChoice.pendingSharePhoto?.displayName).isEqualTo("Tapped.jpeg")
            assertThat(afterChoice.isExporting).isFalse()
            assertThat(afterChoice.exportFailed).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aSlowLibraryPhotoKeepsTheCardOnItsPictureAndLandsAfterARotation() = runTest {
        val hikeId = HikeId("h6")
        val repo = seedRepository(hikeId = hikeId, walkId = "w6")
        val deferredBytes = CompletableDeferred<ByteArray?>()
        val reader = WalkSharePhotoReader { deferredBytes.await() }
        val viewModel =
            createViewModel(hikeId, "w6", repo, FakeUserSettingsRepository(), FakeWalkShareExporter(), reader)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.SelectLibraryPhoto("content://media/picker/42"))
            advanceUntilIdle()
            val loading = expectMostRecentItem()
            assertThat(loading.loadingSource).isEqualTo(WalkSharePictureSource.Library)
            assertThat(loading.pictureSource).isEqualTo(WalkSharePictureSource.Map)
            assertThat(loading.picture).isNotNull()
            cancelAndIgnoreRemainingEvents()
        }

        // Complete the delayed stream while the UI composition is detached (simulating rotation).
        deferredBytes.complete(sampleJpegBytes())
        advanceUntilIdle()

        viewModel.uiState.test {
            advanceUntilIdle()
            val opened = expectMostRecentItem()
            assertThat(opened.pictureSource).isEqualTo(WalkSharePictureSource.Library)
            assertThat(opened.loadingSource).isNull()
            assertThat(opened.isRouteShown).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun resizingTheCardAndBackPreservesTheHorizontalPhotoCrop() = runTest {
        val hikeId = HikeId("h7")
        val repo = seedRepository(hikeId = hikeId, walkId = "w7")
        val viewModel = createViewModel(hikeId, "w7", repo, FakeUserSettingsRepository(), FakeWalkShareExporter())

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.SelectLibraryBytes(sampleJpegBytes()))
            viewModel.onAction(WalkShareAction.SetCanvasSize(canvasSize))
            advanceUntilIdle()

            viewModel.onAction(
                WalkShareAction.SetPhotoFrame(
                    WalkSharePhotoFrame(zoom = 1.0, offset = WalkShareVector(dx = 0.25, dy = 0.0))
                )
            )
            advanceUntilIdle()
            assertThat(expectMostRecentItem().photoFrame.offset.dx).isWithin(1e-6).of(0.25)

            viewModel.onAction(WalkShareAction.SetCanvasSize(WalkShareSize(width = 180.0, height = 320.0)))
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.SetCanvasSize(canvasSize))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().photoFrame.offset.dx).isWithin(1e-6).of(0.25)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun applyCustomLayoutEdits(viewModel: WalkShareViewModel) {
        viewModel.onAction(WalkShareAction.PlaceWidget(WalkShareWidget.STATS, WalkSharePoint(0.0, 0.5)))
        viewModel.onAction(WalkShareAction.RescaleWidget(WalkShareWidget.ROUTE, larger = true, boxSize = boxSize))
        viewModel.onAction(WalkShareAction.SetBoxStyle(WalkShareWidget.STATS, WalkShareBoxStyle.CARD))
        viewModel.onAction(WalkShareAction.SetBoxStyle(WalkShareWidget.ROUTE, WalkShareBoxStyle.CARD))
        viewModel.onAction(WalkShareAction.SetLineColor(WalkShareLineColor.BLACK))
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
        endReason: TrailWalkEndReason = TrailWalkEndReason.REACHED_END,
        route: List<RouteCoordinate> = sampleRoute()
    ): FakeHikeRepository {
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
        exporter: WalkShareCardExporter,
        photoReader: WalkSharePhotoReader = WalkSharePhotoReader { null },
        mapRenderer: FakeTrailMapPictureRenderer = FakeTrailMapPictureRenderer()
    ): WalkShareViewModel = WalkShareViewModel(
        rawHikeId = hikeId.value,
        walkId = walkId,
        hikeRepository = repo,
        userSettingsRepository = settingsRepo,
        cardExporter = exporter,
        photoReader = photoReader,
        mapPictureRenderer = mapRenderer,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )

    private fun sampleFigures() = WalkShareFigures(
        title = "Ridge Loop",
        walkedMeters = 5_000.0,
        activeSeconds = 3_600.0,
        ascentMeters = 420.0,
        descentMeters = 400.0,
        completion = 1.0,
        startedAtEpochMillis = 1_750_000_000_000L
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
        var lastRequest: WalkShareExportRequest? = null

        override suspend fun export(request: WalkShareExportRequest): Result<PreparedSharePhoto> {
            lastRequest = request
            nextFailure?.let {
                nextFailure = null
                return Result.failure(it)
            }
            return Result.success(
                PreparedSharePhoto(
                    file = File("/tmp/walk-share.jpeg"),
                    displayName = "${request.figures.title}-2027-01-15.jpeg",
                    mimeType = "image/jpeg"
                )
            )
        }
    }
}
