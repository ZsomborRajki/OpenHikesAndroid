package app.openhikes.feature.walks

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import app.cash.turbine.test
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.data.PhotoBitmapDecoder
import app.openhikes.core.data.PreparedSharePhoto
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareFormat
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
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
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
    fun aRestoredEditorReportsAMissingWalkOrTrailAfterReadingTheLibrary() = runTest {
        val repo = seedWalkShareRepository(HikeId("trail"), "walk")
        for ((hike, walk) in listOf("trail" to "removed", "removed" to "walk")) {
            val viewModel = mainDispatcherRule.createWalkShareViewModel(
                HikeId(hike),
                walk,
                repo,
                FakeUserSettingsRepository(),
                FakeWalkShareExporter()
            )
            viewModel.uiState.test {
                assertThat(awaitItem().isMissingWalk).isFalse()
                val loaded = awaitItem()
                assertThat(loaded.isMissingWalk).isTrue()
                assertThat(loaded.isLibraryUnavailable).isFalse()
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Test
    fun aRestoredEditorWaitsForTheLibraryAndNeverCallsATemporaryAbsenceADeletion() = runTest {
        val storage = CompletableDeferred<LibraryStorageState>()
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            HikeId("trail"),
            "walk",
            FakeHikeRepository(),
            FakeUserSettingsRepository(),
            FakeWalkShareExporter(),
            libraryStorage = { storage.await() }
        )
        viewModel.uiState.test {
            assertThat(awaitItem().isMissingWalk).isFalse()
            runCurrent()
            expectNoEvents()
            storage.complete(LibraryStorageState.TEMPORARY)
            val loaded = awaitItem()
            assertThat(loaded.isLibraryUnavailable).isTrue()
            assertThat(loaded.isMissingWalk).isFalse()
            assertThat(loaded.canShare).isFalse()
        }
    }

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
        val repo = seedWalkShareRepository(
            hikeId = hikeId,
            walkId = "w1",
            photos = listOf(earlierPhoto, walkPhoto, placeOnly, commonsPhoto),
            walkStart = walkStart
        ).apply { putPhotoBytesForTest(walkPhoto.id, sampleJpegBytes()) }
        val exporter = FakeWalkShareExporter()
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w1",
            repo,
            FakeUserSettingsRepository(),
            exporter
        )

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
    fun anUntitledHikeReachesTheCardAndTheSharedPictureWithNoTitle() = runTest {
        val hikeId = HikeId("h-untitled")
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-untitled", title = "")
        val exporter = FakeWalkShareExporter()
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-untitled",
            repo,
            FakeUserSettingsRepository(),
            exporter
        )

        viewModel.uiState.test {
            viewModel.onAction(WalkShareAction.SelectLibraryBytes(sampleJpegBytes()))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().figures?.title).isEmpty()

            viewModel.onAction(WalkShareAction.ShareCard)
            advanceUntilIdle()
            assertThat(exporter.lastRequest?.figures?.title).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aTrailWithoutHeightsOffersNoProfile() = runTest {
        val hikeId = HikeId("h-flat")
        val route = sampleRoute().map { it.copy(elevationMeters = null) }
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-flat", route = route)
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-flat",
            repo,
            FakeUserSettingsRepository(),
            FakeWalkShareExporter()
        )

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
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-hide")
        val settings = FakeUserSettingsRepository()
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-hide",
            repo,
            settings,
            FakeWalkShareExporter()
        )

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
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-map")
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-map",
            repo,
            FakeUserSettingsRepository(),
            FakeWalkShareExporter()
        )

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
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-missing", photos = listOf(photo))
        val viewModel =
            mainDispatcherRule.createWalkShareViewModel(
                hikeId,
                "w-missing",
                repo,
                FakeUserSettingsRepository(),
                FakeWalkShareExporter()
            )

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
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w-shape")
        val settingsRepo = FakeUserSettingsRepository()
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-shape",
            repo,
            settingsRepo,
            FakeWalkShareExporter()
        )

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
    fun routeChangedWalkWithholdsClimbAndWalkedStretches() = runTest {
        val hikeId = HikeId("h2")
        val repo = seedWalkShareRepository(
            hikeId = hikeId,
            walkId = "w-old",
            routeRevisionOverride = "stale-revision",
            endReason = TrailWalkEndReason.ROUTE_CHANGED
        )
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w-old",
            repo,
            FakeUserSettingsRepository(),
            FakeWalkShareExporter()
        )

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
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w3")
        val settingsRepo = FakeUserSettingsRepository()
        val first = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w3",
            repo,
            settingsRepo,
            FakeWalkShareExporter()
        )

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
            assertThat(updated.selectedWidget).isEqualTo(WalkShareWidget.ROUTE)

            first.onAction(WalkShareAction.StepWidget(WalkShareWidget.STATS, WalkShareStep.DOWN, boxSize))
            first.onAction(WalkShareAction.CenterWidget(WalkShareWidget.STATS, boxSize))
            advanceUntilIdle()
            assertThat(expectMostRecentItem().layout.stats.center.x).isWithin(1e-6).of(0.5)
            cancelAndIgnoreRemainingEvents()
        }

        val second = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w3",
            repo,
            settingsRepo,
            FakeWalkShareExporter()
        )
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
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w4")
        val exporter = FakeWalkShareExporter()
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w4",
            repo,
            FakeUserSettingsRepository(),
            exporter
        )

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
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w5")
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
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w5",
            repo,
            FakeUserSettingsRepository(),
            gatedExporter
        )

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
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w6")
        val deferredBitmap = CompletableDeferred<Bitmap?>()
        val reader = WalkSharePhotoReader { _, _ -> deferredBitmap.await() }
        val viewModel =
            mainDispatcherRule.createWalkShareViewModel(
                hikeId,
                "w6",
                repo,
                FakeUserSettingsRepository(),
                FakeWalkShareExporter(),
                reader
            )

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
        deferredBitmap.complete(PhotoBitmapDecoder.decodeUprightBitmap(sampleJpegBytes(), 2688))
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
    fun aPictureLandingLongAfterTheScreenLeftLeavesTheOneItComesBackToDrawable() = runTest {
        val hikeId = HikeId("h6-away")
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w6-away")
        val slowPhoto = CompletableDeferred<Bitmap?>()
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w6-away",
            repo,
            FakeUserSettingsRepository(),
            FakeWalkShareExporter(),
            photoReader = { _, _ -> slowPhoto.await() }
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            viewModel.onAction(WalkShareAction.SelectLibraryPhoto("content://media/picker/43"))
            runCurrent()
            cancelAndIgnoreRemainingEvents()
        }
        val leftOn = viewModel.uiState.value
        assertThat(leftOn.pictureSource).isEqualTo(WalkSharePictureSource.Map)

        // Past the five seconds the state is kept up to date for after the screen has gone.
        advanceTimeBy(5_001)
        slowPhoto.complete(PhotoBitmapDecoder.decodeUprightBitmap(sampleJpegBytes(), 2688))
        advanceUntilIdle()

        // What a recreated screen draws first: still the picture it left, which must be whole.
        val cameBackTo = viewModel.uiState.value
        assertThat(cameBackTo.picture).isSameInstanceAs(leftOn.picture)
        assertThat(cameBackTo.picture?.asAndroidBitmap()?.isRecycled).isFalse()

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().pictureSource).isEqualTo(WalkSharePictureSource.Library)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anUnreadableLibraryPhotoKeepsThePreviousCardAndReportsFailure() = runTest {
        val hikeId = HikeId("h6-fail")
        val walkStart = 1_800_000_000_000L
        val existingPhoto = HikePhoto(id = "existing", hikeId = hikeId, capturedAtEpochMillis = walkStart + 600_000L)
        val repo = seedWalkShareRepository(
            hikeId = hikeId,
            walkId = "w6-fail",
            photos = listOf(existingPhoto),
            walkStart = walkStart
        ).apply { putPhotoBytesForTest(existingPhoto.id, sampleJpegBytes()) }
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId = hikeId,
            walkId = "w6-fail",
            repo = repo,
            settingsRepo = FakeUserSettingsRepository(),
            exporter = FakeWalkShareExporter(),
            photoReader = WalkSharePhotoReader { _, _ -> null }
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val before = expectMostRecentItem()
            assertThat(before.pictureSource).isEqualTo(WalkSharePictureSource.Photo("existing"))
            assertThat(before.picture).isNotNull()

            viewModel.onAction(WalkShareAction.SelectLibraryPhoto("content://media/picker/oversized"))
            advanceUntilIdle()
            val after = expectMostRecentItem()
            assertThat(after.pictureSource).isEqualTo(WalkSharePictureSource.Photo("existing"))
            assertThat(after.picture).isSameInstanceAs(before.picture)
            assertThat(after.loadingSource).isNull()
            assertThat(after.photoLoadFailed).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun resizingTheCardAndBackPreservesTheHorizontalPhotoCrop() = runTest {
        val hikeId = HikeId("h7")
        val repo = seedWalkShareRepository(hikeId = hikeId, walkId = "w7")
        val viewModel = mainDispatcherRule.createWalkShareViewModel(
            hikeId,
            "w7",
            repo,
            FakeUserSettingsRepository(),
            FakeWalkShareExporter()
        )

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

    private fun sampleFigures() = WalkShareFigures(
        title = "Ridge Loop",
        coveredMeters = 5_000.0,
        walkedMeters = 5_000.0,
        activeSeconds = 3_600.0,
        ascentMeters = 420.0,
        descentMeters = 400.0,
        completion = 1.0,
        startedAtEpochMillis = 1_750_000_000_000L
    )
}
