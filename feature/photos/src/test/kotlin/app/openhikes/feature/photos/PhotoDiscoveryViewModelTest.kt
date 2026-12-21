package app.openhikes.feature.photos

import app.openhikes.core.data.PhotoMetadataCodec
import app.openhikes.core.data.PickedPhotoMatchReader
import app.openhikes.core.data.SeededPhotoGenerator
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PhotoMatchEvidence
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakePhotoFileIo
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoDiscoveryViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val id = HikeId("hike")
    private val io = FakePhotoFileIo()
    private val hike = Hike(
        id = id,
        title = "Timed Hike",
        dateEpochMillis = start,
        distanceMeters = 1_000.0,
        route = listOf(
            RouteCoordinate(47.70, 12.80, timestampEpochMillis = start),
            RouteCoordinate(47.71, 12.81, timestampEpochMillis = start + MINUTE_MILLIS),
            RouteCoordinate(
                47.71,
                12.81,
                timestampEpochMillis = start + 3 * MINUTE_MILLIS,
                boundary = RouteBoundary.PAUSED
            ),
            RouteCoordinate(47.72, 12.82, timestampEpochMillis = start + 4 * MINUTE_MILLIS)
        )
    )
    private val repo = FakeHikeRepository(listOf(hike))

    @Test
    fun onlyReadableMatchingPicksReachPreviewAndNothingSavesBeforeAdd() = runTest {
        val viewModel = viewModel()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.phase).isEqualTo(PhotoDiscoveryPhase.Choose)

        val onRoute = "content://picker/in"
        val duringPause = "content://picker/pause"
        val beforeHike = "content://picker/before"
        val withoutTime = "content://picker/no-time"
        val neverPicked = "content://picker/other"
        register(onRoute, "match", start + 30_000L)
        register(duringPause, "pause", start + 2 * MINUTE_MILLIS)
        register(beforeHike, "before", start - 1_000L)
        register(neverPicked, "unselected", start + 10_000L)
        io.registerPickedUri(withoutTime, SeededPhotoGenerator.generateJpeg(0), "no-time")

        viewModel.onAction(
            PhotoDiscoveryAction.PickedPhotos(
                listOf("content://picker/unreadable", onRoute, duringPause, beforeHike, withoutTime)
            )
        )
        advanceUntilIdle()
        val preview = viewModel.results()
        assertThat(preview.photoReadFailed).isTrue()
        assertThat(preview.matches.single().evidence).isEqualTo(PhotoMatchEvidence.TIME)
        assertThat(preview.selectedIds).containsExactly("match")
        assertThat(viewModel.loadDiscoveryThumbnail("match")).isNotNull()
        assertThat(repo.observeHike(id).first()!!.photos).isEmpty()

        viewModel.onAction(PhotoDiscoveryAction.AddSelected)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.shouldClose).isTrue()
        assertThat(repo.observeHike(id).first()!!.photos.single().assetLocalIdentifier).isEqualTo("match")
    }

    @Test
    fun restoredPickerResultWaitsForTheHikeToLoad() = runTest {
        val uri = "content://picker/restored"
        register(uri, "asset", start + 10_000L)
        val viewModel = viewModel()

        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(listOf(uri)))
        advanceUntilIdle()

        assertThat(viewModel.results().selectedIds).containsExactly("asset")
        assertThat(repo.observeHike(id).first()!!.photos).isEmpty()
    }

    @Test
    fun cancelAndRepeatPickKeepReviewAndDeselectedAssets() = runTest {
        val viewModel = viewModel()
        val first = "content://picker/first"
        val alias = "content://picker/first-from-another-source"
        val second = "content://picker/second"
        register(first, "one", start + 10_000L)
        register(alias, "one", start + 10_000L)
        register(second, "two", start + 11_000L)
        advanceUntilIdle()

        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(emptyList()))
        assertThat(viewModel.uiState.value.phase).isEqualTo(PhotoDiscoveryPhase.Choose)
        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(listOf(first)))
        advanceUntilIdle()
        viewModel.onAction(PhotoDiscoveryAction.ToggleSelection("one"))
        val previous = viewModel.uiState.value
        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(emptyList()))
        assertThat(viewModel.uiState.value).isEqualTo(previous)

        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(listOf(alias, second)))
        advanceUntilIdle()
        assertThat(viewModel.results().matches.map { it.id }).containsExactly("one", "two")
        assertThat(viewModel.results().selectedIds).containsExactly("two")

        viewModel.onAction(PhotoDiscoveryAction.AddSelected)
        advanceUntilIdle()
        assertThat(viewModel.results().matches.map { it.id }).containsExactly("one")
        assertThat(viewModel.results().selectedIds).isEmpty()

        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(listOf(second)))
        advanceUntilIdle()
        assertThat(viewModel.results().matches.map { it.id }).containsExactly("one")
        assertThat(repo.observeHike(id).first()!!.photos.single().assetLocalIdentifier).isEqualTo("two")
    }

    @Test
    fun changedBytesAtTheSameUriAreNotAttachedUntilReviewedAgain() = runTest {
        val viewModel = viewModel()
        val uri = "content://picker/edited"
        register(uri, "asset", start + 20_000L)
        advanceUntilIdle()
        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(listOf(uri)))
        advanceUntilIdle()

        register(uri, "asset", start + 20_000L, seed = 1)
        viewModel.onAction(PhotoDiscoveryAction.AddSelected)
        advanceUntilIdle()
        assertThat(viewModel.results().importFailed).isTrue()
        assertThat(viewModel.results().selectedIds).containsExactly("asset")
        assertThat(repo.observeHike(id).first()!!.photos).isEmpty()

        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(listOf(uri)))
        advanceUntilIdle()
        viewModel.onAction(PhotoDiscoveryAction.AddSelected)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.shouldClose).isTrue()
        assertThat(repo.observeHike(id).first()!!.photos).hasSize(1)
    }

    @Test
    fun repickingAUriReplacesItsPreviewEvenIfItsIdentityChangedOrItNoLongerMatches() = runTest {
        val viewModel = viewModel()
        val replaced = "content://picker/replaced"
        val stable = "content://picker/stable"
        register(replaced, "old", start + 10_000L)
        register(stable, "stable", start + 15_000L)
        advanceUntilIdle()

        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(listOf(replaced, stable)))
        advanceUntilIdle()
        assertThat(viewModel.results().selectedIds).containsExactly("old", "stable")

        register(replaced, "new", start + 20_000L)
        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(listOf(replaced)))
        advanceUntilIdle()
        assertThat(viewModel.results().selectedIds).containsExactly("new", "stable")

        io.registerPickedUri(replaced, SeededPhotoGenerator.generateJpeg(0), "new")
        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(listOf(replaced)))
        advanceUntilIdle()
        assertThat(viewModel.results().selectedIds).containsExactly("stable")
    }

    @Test
    fun routeEditDuringImportRequiresReviewingTheNewPlacement() = runTest {
        val viewModel = viewModel()
        val uri = "content://picker/pending"
        register(uri, "asset", start + 30_000L)
        advanceUntilIdle()
        viewModel.onAction(PhotoDiscoveryAction.PickedPhotos(listOf(uri)))
        advanceUntilIdle()
        val oldCoordinate = viewModel.results().matches.single().coordinate

        val release = CompletableDeferred<Unit>()
        io.readGate = release
        viewModel.onAction(PhotoDiscoveryAction.AddSelected)
        runCurrent()
        val newRoute = hike.route.map { it.copy(latitude = it.latitude + 0.001) }
        repo.applyRouteEdit(
            hikeId = id,
            expectedCurrentRoute = hike.route,
            edited = EditedLine(
                route = newRoute,
                lengthMeters = 1_000.0,
                removedMeters = 0.0,
                removedSeconds = 0.0,
                cuts = EditedLine.Cuts(range = null),
                steps = emptyList(),
                notOnFoot = RouteEdit.NotOnFoot(isChecked = true),
                start = EditedLine.ClockEnd.Unchanged,
                end = EditedLine.ClockEnd.Unchanged,
                revision = TrailWalkRecord.routeRevision(newRoute)
            )
        )
        release.complete(Unit)
        advanceUntilIdle()

        assertThat(repo.observeHike(id).first()!!.photos).isEmpty()
        val updated = viewModel.results()
        assertThat(updated.selectedIds).containsExactly("asset")
        assertThat(updated.matches.single().coordinate.latitude).isWithin(0.00001).of(oldCoordinate.latitude + 0.001)
    }

    private fun viewModel() = PhotoDiscoveryViewModel(
        rawHikeId = id.value,
        hikeRepository = repo,
        reader = PickedPhotoMatchReader(io, mainDispatcherRule.testDispatcher),
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )

    private fun register(uri: String, asset: String, time: Long, seed: Int = 0) {
        val file = temporaryFolder.newFile().apply { writeBytes(SeededPhotoGenerator.generateJpeg(seed)) }
        check(PhotoMetadataCodec.stampCaptureMetadata(file, time, null, ZoneOffset.ofHours(-8)))
        io.registerPickedUri(uri, file.readBytes(), asset)
    }

    private fun PhotoDiscoveryViewModel.results(): PhotoDiscoveryPhase.Results =
        uiState.value.phase as PhotoDiscoveryPhase.Results

    private companion object {
        val start = Instant.parse("2026-02-02T00:01:00Z").toEpochMilli()
        const val MINUTE_MILLIS = 60_000L
    }
}
