package app.openhikes.feature.hikes

import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxTrackChooser
import app.openhikes.core.model.LeftOutPhotos
import app.openhikes.core.testing.CrowdedTrailFixture
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeHikeRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GpxImportBatchTest {
    @Test
    fun aBrokenFileBetweenGoodOnesKeepsTheGoodOnesAndIsNamedWithItsReason() = runTest {
        val repo = repoWithFiles()
        val batch = GpxImportBatch(listOf(LOOP_URI, BROKEN_URI, CROWDED_URI))

        val outcome = batch.runOn(repo, this)

        assertThat(repo.hikes.first().map { it.displayTitle }).hasSize(2)
        val summary = outcome.summary
        assertThat(summary.importedHikeCount).isEqualTo(2)
        assertThat(summary.failures).containsExactly(
            GpxImportFileNote(position = 2, fileName = "Broken.gpx", failure = GpxImportFailure.UNREADABLE)
        )
        // The crowded file kept its hike without its last place: said, naming the file.
        assertThat(summary.leftOut).containsExactly(
            GpxImportFileNote(position = 3, fileName = "Crowded.gpx", placesPastLimit = 1)
        )
        assertThat(summary.stoppedCount).isEqualTo(0)
        assertThat(summary.pastLimitCount).isEqualTo(0)
        assertThat(summary.leavesSomethingOut).isTrue()
        // The last file's hike leads, as iOS leaves the last of several files on the map.
        assertThat(outcome.landingHikes.map { it.displayTitle })
            .containsExactly(CrowdedTrailFixture.TITLE, TestFixtures.THUMSEE_LOOP_FAST_TITLE)
            .inOrder()
    }

    @Test
    fun aZipWithPicturesLeftOutIsNamedWithThem() = runTest {
        val repo = repoWithFiles()
        val unopened = LeftOutPhotos(count = 1, fileNames = listOf("photo-2.tiff"))
        val tooLarge = LeftOutPhotos(count = 1, fileNames = listOf("photo-3.dng"))

        val outcome = GpxImportBatch(listOf(LOOP_URI, CROWDED_URI)).run(
            scope = this,
            nameOf = repo::documentDisplayName,
            import = { uri ->
                val result = repo.importGpxUri(uri) as GpxImportResult.Success
                if (uri == LOOP_URI) result.copy(unopenedPhotos = unopened, tooLargePhotos = tooLarge) else result
            }
        )

        val note = outcome.summary.leftOut.first()
        assertThat(note)
            .isEqualTo(GpxImportFileNote(1, "Thumsee.gpx", unopenedPhotos = unopened, tooLargePhotos = tooLarge))
        assertThat(note.leftOut.unopenedPhotos).isEqualTo(unopened)
        assertThat(note.leftOut.tooLargePhotos).isEqualTo(tooLarge)
        // A summary the version before saved knows no such photos, and is still told.
        val before = """{"importedHikeCount":1,"notes":[{"position":1,"fileName":"Thumsee.gpx","photosLeftOut":2}]}"""
        assertThat(decodeBatchSummary(before)?.leftOut)
            .containsExactly(GpxImportFileNote(1, "Thumsee.gpx", photosLeftOut = 2))
    }

    @Test
    fun theSameDocumentPickedTwiceIsReadOnce() = runTest {
        val repo = repoWithFiles()
        val batch = GpxImportBatch(listOf(LOOP_URI, LOOP_URI))

        val outcome = batch.runOn(repo, this)

        assertThat(batch.isSingleFile).isTrue()
        assertThat(repo.importedUris).containsExactly(LOOP_URI)
        assertThat(outcome.summary.importedHikeCount).isEqualTo(1)
        assertThat(outcome.summary.leavesSomethingOut).isFalse()
    }

    @Test
    fun filesPastTheLimitAreCountedAndNeverRead() = runTest {
        val repo = repoWithFiles()
        val batch = GpxImportBatch(listOf(LOOP_URI, CROWDED_URI, BROKEN_URI), maxFiles = 2)

        val outcome = batch.runOn(repo, this)

        assertThat(repo.importedUris).containsExactly(LOOP_URI, CROWDED_URI).inOrder()
        assertThat(outcome.summary.pastLimitCount).isEqualTo(1)
        assertThat(outcome.summary.maxFiles).isEqualTo(2)
        assertThat(outcome.summary.failures).isEmpty()
    }

    @Test
    fun aMultiTrackFileWhoseChoiceIsCancelledIsSkippedAloneAndSaysNothing() = runTest {
        val repo = repoWithFiles()
        repo.registerUriPayload(THREE_DAYS_URI, TestFixtures.thumseeThreeDaysGpxBytes(), "Three days.gpx")
        val asked = mutableListOf<String?>()
        val batch = GpxImportBatch(listOf(LOOP_URI, THREE_DAYS_URI, CROWDED_URI))

        val outcome = batch.runOn(repo, this) { question ->
            asked += question.fileName
            emptySet()
        }

        // The choice names its file, and cancelling it skips that file only.
        assertThat(asked).containsExactly("Three days.gpx")
        assertThat(outcome.summary.importedHikeCount).isEqualTo(2)
        assertThat(outcome.summary.notes.map { it.position }).containsExactly(3)
    }

    @Test
    fun stoppingWhileAFileNeverAnswersReturnsAtOnceKeepingWhatIsDone() = runTest {
        val repo = repoWithFiles()
        val stuck = CompletableDeferred<Unit>()
        repo.importGatesByUri[CROWDED_URI] = stuck
        val batch = GpxImportBatch(listOf(LOOP_URI, CROWDED_URI, BROKEN_URI))
        val progress = mutableListOf<GpxImportProgress>()

        val running = async { batch.runOn(repo, this@runTest, onFileStarted = progress::add) }
        advanceUntilIdle()
        assertThat(progress).containsExactly(GpxImportProgress(1, 3), GpxImportProgress(2, 3)).inOrder()
        assertThat(running.isCompleted).isFalse()

        batch.stop()
        advanceUntilIdle()
        val outcome = running.await()

        assertThat(outcome.summary.importedHikeCount).isEqualTo(1)
        assertThat(outcome.summary.stoppedCount).isEqualTo(2)
        assertThat(outcome.landingHikes.map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        // The provider answering late keeps nothing, and the file after it is never read.
        stuck.complete(Unit)
        advanceUntilIdle()
        assertThat(repo.hikes.first().map { it.displayTitle }).containsExactly(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        assertThat(repo.importedUris).doesNotContain(BROKEN_URI)
    }

    @Test
    fun aStopWhileAFileIsBeingWrittenWaitsForItAndCountsIt() = runTest {
        val repo = repoWithFiles()
        val write = CompletableDeferred<Unit>()
        repo.commitHold = write
        val batch = GpxImportBatch(listOf(LOOP_URI, CROWDED_URI))

        val running = async { batch.runOn(repo, this@runTest) }
        advanceUntilIdle()
        batch.stop()
        advanceUntilIdle()
        assertThat(running.isCompleted).isFalse()

        write.complete(Unit)
        val outcome = running.await()

        // The summary says what is really in the library: the file written as Stop came is in it.
        assertThat(repo.hikes.first()).hasSize(1)
        assertThat(outcome.summary.importedHikeCount).isEqualTo(1)
        assertThat(outcome.summary.stoppedCount).isEqualTo(1)
        assertThat(outcome.landingHikes).hasSize(1)
        assertThat(repo.importedUris).containsExactly(LOOP_URI)
    }

    @Test
    fun aProviderThatNeverSaysTheNameHoldsUpNeitherAHikeNorAReason() = runTest {
        val repo = repoWithFiles()
        val batch = GpxImportBatch(listOf(LOOP_URI, BROKEN_URI))
        val never = CompletableDeferred<String?>()

        val running = async {
            batch.runOn(repo, this@runTest, nameOf = { withContext(NonCancellable) { never.await() } })
        }
        advanceUntilIdle()
        val isDone = running.isCompleted
        never.complete(null)

        assertThat(isDone).isTrue()
        assertThat(running.await().summary.importedHikeCount).isEqualTo(1)
        // Named by its place among the files instead.
        assertThat(running.await().summary.failures).containsExactly(
            GpxImportFileNote(position = 2, fileName = null, failure = GpxImportFailure.UNREADABLE)
        )
    }

    @Test
    fun aFileNameIsShownOnOneLineWithoutControlsAndCutWhenLong() {
        assertThat(displayableFileName("Day 1\n.gpx")).isEqualTo("Day 1 .gpx")
        assertThat(displayableFileName("\u202Excg.gpx\u0007")).isEqualTo("xcg.gpx")
        assertThat(displayableFileName("יום 2.gpx")).isEqualTo("יום 2.gpx")
        assertThat(displayableFileName(" \u0000 ")).isNull()
        assertThat(displayableFileName(null)).isNull()
        assertThat(displayableFileName("x".repeat(200) + ".gpx"))
            .isEqualTo("x".repeat(MAX_SHOWN_FILE_NAME_CHARACTERS) + "…")
        // Cut on a whole character: an emoji and its variation selector stay together.
        val emoji = checkNotNull(displayableFileName("🏔️".repeat(200) + ".gpx"))
        assertThat(emoji).endsWith("🏔️…")
        assertThat(emoji.removeSuffix("…").replace("🏔️", "")).isEmpty()
    }

    private fun repoWithFiles(): FakeHikeRepository = FakeHikeRepository().apply {
        registerUriPayload(LOOP_URI, TestFixtures.thumseeLoopFastGpxBytes(), "Thumsee.gpx")
        registerUriPayload(BROKEN_URI, "<gpx><trk>".encodeToByteArray(), "Broken.gpx")
        registerUriPayload(
            CROWDED_URI,
            CrowdedTrailFixture.gpxBytes(placeCount = 201, photoMarkerCount = 0),
            "Crowded.gpx"
        )
    }

    /** Runs the batch with each read in [scope], as a ViewModel runs it in its own. */
    private suspend fun GpxImportBatch.runOn(
        repo: FakeHikeRepository,
        scope: CoroutineScope,
        onFileStarted: (GpxImportProgress) -> Unit = {},
        nameOf: suspend (String) -> String? = repo::documentDisplayName,
        chooser: GpxTrackChooser = GpxTrackChooser.EveryTrack
    ): GpxImportBatchOutcome = run(
        scope = scope,
        nameOf = nameOf,
        import = { uri -> repo.importGpxUri(uri, chooser) },
        onFileStarted = onFileStarted
    )

    private companion object {
        const val LOOP_URI = "content://com.android.externalstorage.documents/document/primary%3AThumsee.gpx"
        const val BROKEN_URI = "content://com.android.externalstorage.documents/document/primary%3ABroken.gpx"
        const val CROWDED_URI = "content://com.android.externalstorage.documents/document/primary%3ACrowded.gpx"
        const val THREE_DAYS_URI = "content://com.android.externalstorage.documents/document/primary%3AThree.gpx"
    }
}
