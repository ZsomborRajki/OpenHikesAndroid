package app.openhikes.feature.hikes

import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.HikeId
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IncomingGpxImportViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun asksWhichTracksOfAMultiTrackFileToKeepAndOpensTheFirstKeptOnce() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(TRAVERSE_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray(), "Traverse.gpx")
        val viewModel = IncomingGpxImportViewModel(repo, FakeUserSettingsRepository())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(TRAVERSE_URI)
        advanceUntilIdle()

        // A file holding several tracks waits on the same choice the library's picker asks.
        val choice = checkNotNull(viewModel.uiState.value.trackChoice)
        assertThat(choice.question.tracks.map { it.title }).containsExactly(DAY_ONE_TITLE, DAY_TWO_TITLE).inOrder()
        assertThat(repo.hikes.first()).isEmpty()

        viewModel.onToggleTrack(0)
        viewModel.onConfirmTrackChoice()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.trackChoice).isNull()
        assertThat(repo.hikes.first().map { it.displayTitle }).containsExactly(DAY_TWO_TITLE)
        val request = checkNotNull(viewModel.uiState.value.hikeToOpen)
        assertThat(request.hikeId).isEqualTo(hikeIdTitled(repo, DAY_TWO_TITLE))
        assertThat(viewModel.uiState.value.failure).isNull()

        viewModel.onHikeOpened(request.token)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
    }

    @Test
    fun genericallyTypedFileIsImportedOnlyWhenItsDisplayNameIsGpx() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(TRAVERSE_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray(), "notes.txt")
        val viewModel = IncomingGpxImportViewModel(repo, FakeUserSettingsRepository())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(TRAVERSE_URI, requireGpxFileName = true)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.failure).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(repo.hikes.first()).isEmpty()

        viewModel.onDismissFailure()
        advanceUntilIdle()
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        viewModel.onIncomingGpx(LOOP_URI, requireGpxFileName = true)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.failure).isNull()
        assertThat(viewModel.uiState.value.hikeToOpen).isNotNull()
    }

    @Test
    fun cancellingTheTrackChoiceImportsNothingAndOpensNothing() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(TRAVERSE_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray(), "Traverse.gpx")
        val viewModel = IncomingGpxImportViewModel(repo, FakeUserSettingsRepository())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(TRAVERSE_URI)
        advanceUntilIdle()
        viewModel.onCancelTrackChoice()
        advanceUntilIdle()

        assertThat(repo.hikes.first()).isEmpty()
        assertThat(viewModel.uiState.value.trackChoice).isNull()
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        assertThat(viewModel.uiState.value.failure).isNull()
    }

    @Test
    fun explainsWhyAFileCouldNotBeImportedUntilDismissed() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(BROKEN_URI, "<gpx><trk>".encodeToByteArray(), "Broken.gpx")
        val viewModel = IncomingGpxImportViewModel(repo, FakeUserSettingsRepository())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(BROKEN_URI)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.failure).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(viewModel.uiState.value.hikeToOpen).isNull()
        assertThat(repo.hikes.first()).isEmpty()

        viewModel.onDismissFailure()
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.failure).isNull()
    }

    @Test
    fun importsFilesHandedOverBackToBackInArrivalOrderWithoutDroppingOne() = runTest {
        val repo = FakeHikeRepository()
        repo.registerUriPayload(TRAVERSE_URI, TWO_DAY_TRAVERSE_GPX.encodeToByteArray(), "Traverse.gpx")
        repo.registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        val viewModel = IncomingGpxImportViewModel(repo, FakeUserSettingsRepository())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onIncomingGpx(TRAVERSE_URI)
        viewModel.onIncomingGpx(LOOP_URI)
        advanceUntilIdle()
        // The second file waits behind the first file's track choice.
        assertThat(repo.hikes.first()).isEmpty()
        viewModel.onConfirmTrackChoice()
        advanceUntilIdle()

        assertThat(repo.hikes.first().map { it.displayTitle })
            .containsExactly(DAY_ONE_TITLE, DAY_TWO_TITLE, TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        val latest = checkNotNull(viewModel.uiState.value.hikeToOpen)
        assertThat(latest.hikeId).isEqualTo(hikeIdTitled(repo, TestFixtures.THUMSEE_LOOP_FAST_TITLE))

        // Acknowledging an older request never swallows the newer one waiting to open.
        viewModel.onHikeOpened(latest.token - 1)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.hikeToOpen).isEqualTo(latest)
    }

    private suspend fun hikeIdTitled(repo: FakeHikeRepository, title: String): HikeId =
        repo.hikes.first().single { it.displayTitle == title }.id

    private companion object {
        const val TRAVERSE_URI = "content://com.example.mail.attachments/message/7/attachment/2"
        const val LOOP_URI = "content://com.android.externalstorage.documents/document/primary%3AThumsee.gpx"
        const val BROKEN_URI = "content://com.android.externalstorage.documents/document/primary%3ABroken.gpx"
        const val DAY_ONE_TITLE = "Thumsee Traverse Day 1"
        const val DAY_TWO_TITLE = "Thumsee Traverse Day 2"
        val TWO_DAY_TRAVERSE_GPX = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="OpenHikesTests" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><name>$DAY_ONE_TITLE</name><trkseg>
                <trkpt lat="47.7184" lon="12.8318"/>
                <trkpt lat="47.7192" lon="12.8336"/>
                <trkpt lat="47.7201" lon="12.8352"/>
              </trkseg></trk>
              <trk><name>$DAY_TWO_TITLE</name><trkseg>
                <trkpt lat="47.7201" lon="12.8352"/>
                <trkpt lat="47.7213" lon="12.8371"/>
                <trkpt lat="47.7226" lon="12.8390"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent()
    }
}
