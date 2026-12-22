package app.openhikes.feature.places

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.data.DiskStagedPlacePhotoStore
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a large batch of real photographs staged on Add Place keeps on the heap once the production
 * renderer has drawn their previews: the previews alone, never the originals.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddHikePlaceStagedPhotosTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val photoFileIo = FakePhotoFileIo()

    @Test
    fun aLargeBatchOfRealPhotosKeepsOnlyBoundedPreviewsOnTheHeapAndSavesThemAll() = runTest {
        val dispatcher = mainDispatcherRule.testDispatcher
        val stagingDir = tempFolder.newFolder("staged_place_photos")
        val store = DiskStagedPlacePhotoStore(
            rootDir = stagingDir,
            photoFileIo = photoFileIo,
            cleanupScope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        val hikeId = HikeId("h-large-batch")
        val repo = ridgeRepository(hikeId)
        val viewModel = createViewModel(repo, hikeId, store)
        val seedDir = tempFolder.newFolder("seeded_photos")
        val seededBytes = seedPhotoFiles(seedDir)
        val uris = (0 until BATCH_COUNT).map { index ->
            "content://media/picker/0/large/media/$index".also { uri ->
                photoFileIo.registerPickedFile(uri, File(seedDir, "seed-$index.jpg"), "media:${1_000 + index}")
            }
        }
        assertThat(seededBytes).isAtLeast(MIN_SEEDED_BATCH_BYTES)

        // A first pick warms the decoder and renderer up before the heap is read.
        viewModel.onStageLibraryPhotos(uris.take(1))
        advanceUntilIdle()
        val heapBefore = settledUsedHeapBytes()

        // Two more trips to the picker, at most ten pictures each as the picker allows.
        viewModel.onStageLibraryPhotos(uris.subList(1, PICK_LIMIT + 1))
        advanceUntilIdle()
        viewModel.onStageLibraryPhotos(uris.drop(PICK_LIMIT + 1))
        advanceUntilIdle()

        val staged = viewModel.uiState.value.stagedPhotos
        val retained = (settledUsedHeapBytes() - heapBefore).coerceAtLeast(0L)
        assertThat(staged).hasSize(BATCH_COUNT)
        assertThat(stagingDir.listFiles().orEmpty().sumOf { it.length() }).isEqualTo(seededBytes)
        staged.forEach { photo ->
            assertThat(previewLongEdge(requireNotNull(photo.previewBytes))).isAtMost(PREVIEW_MAX_EDGE_PX)
        }
        val previewBytes = staged.sumOf { it.previewBytes?.size?.toLong() ?: 0L }
        assertThat(previewBytes).isLessThan(seededBytes / PREVIEW_SHARE_DIVISOR)
        assertThat(retained).isLessThan(seededBytes / RETAINED_SHARE_DIVISOR)

        viewModel.onConfirmAdd()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.addedPlaceId).isNotNull()
        assertThat(repo.observeHike(hikeId).first()!!.photos).hasSize(BATCH_COUNT)
        assertThat(stagingDir.listFiles().orEmpty()).isEmpty()
    }

    private fun ridgeRepository(hikeId: HikeId) = FakeHikeRepository(
        listOf(
            Hike(
                id = hikeId,
                title = "Ridge Loop",
                distanceMeters = 1_000.0,
                dateEpochMillis = 10_000L,
                route = listOf(RouteCoordinate(47.7184, 12.8317), RouteCoordinate(47.7220, 12.8290))
            )
        )
    )

    private fun createViewModel(repo: FakeHikeRepository, hikeId: HikeId, store: DiskStagedPlacePhotoStore) =
        AddHikePlaceViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = INITIAL.latitude,
            initialLongitude = INITIAL.longitude,
            hikeRepository = repo,
            userSettingsRepository = FakeUserSettingsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = INITIAL, zoom = 15.0)) },
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            stagedPlacePhotoStore = store,
            savedState = SavedStateHandle()
        )

    private fun previewLongEdge(preview: ByteArray): Int {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(preview, 0, preview.size, bounds)
        return maxOf(bounds.outWidth, bounds.outHeight)
    }

    /** Writes [BATCH_COUNT] copies of one full-size noisy JPEG and returns their total size. */
    private fun seedPhotoFiles(dir: File): Long {
        val random = Random(SEED)
        val bitmap = Bitmap.createBitmap(SEED_WIDTH_PX, SEED_HEIGHT_PX, Bitmap.Config.ARGB_8888)
        val row = IntArray(SEED_WIDTH_PX)
        for (y in 0 until SEED_HEIGHT_PX) {
            for (x in 0 until SEED_WIDTH_PX) row[x] = random.nextInt() or OPAQUE
            bitmap.setPixels(row, 0, SEED_WIDTH_PX, 0, y, SEED_WIDTH_PX, 1)
        }
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, FULL_QUALITY, it) }
        bitmap.recycle()
        repeat(BATCH_COUNT) { index -> File(dir, "seed-$index.jpg").outputStream().use(jpeg::writeTo) }
        return BATCH_COUNT.toLong() * jpeg.size()
    }

    private fun settledUsedHeapBytes(): Long {
        val runtime = Runtime.getRuntime()
        repeat(GC_PASSES) { System.gc() }
        return runtime.totalMemory() - runtime.freeMemory()
    }

    private companion object {
        val INITIAL = GeoCoordinate(47.7185, 12.8318)
        const val PICK_LIMIT = 10
        const val BATCH_COUNT = 1 + 2 * PICK_LIMIT
        const val SEED = 414
        const val SEED_WIDTH_PX = 1_200
        const val SEED_HEIGHT_PX = 900
        const val OPAQUE = -0x1000000
        const val FULL_QUALITY = 100
        const val MIN_SEEDED_BATCH_BYTES = 20L * 1024L * 1024L
        const val PREVIEW_MAX_EDGE_PX = 400
        const val PREVIEW_SHARE_DIVISOR = 8L
        const val RETAINED_SHARE_DIVISOR = 4L
        const val GC_PASSES = 3
    }
}
