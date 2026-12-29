package app.openhikes.core.data

import android.net.Uri
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.database.entity.HealthConnectExportEntity
import app.openhikes.core.database.entity.TrailDraftEntity
import app.openhikes.core.database.entity.TrailStopRecentEntity
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryRecoveryState
import app.openhikes.core.model.RetainedLibraryState
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class LibraryRecoveryRepositoryTest : LibraryRecoveryFixture() {
    @Test
    fun aTruncatedPortableDatabaseKeepsOldPhotosThroughCleanupAndBackupRecovery() = runTest {
        seedLibraryThenDamage(portable)
        portable.writeBytes(byteArrayOf())
        val original = photos.resolve("photo.jpeg")
        check(original.setLastModified(1_000L))
        val before = snapshot()
        val launch = openLibrary()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val hikes = createTestHikeRepository(
            context,
            launch.portable,
            launch.local,
            LibraryHikePhotoStore(
                libraryStorage = launch.storage,
                durableDirectory = photos,
                temporaryDirectory = context.cacheDir.resolve("temporary"),
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            ),
            dispatcher,
            clock = TestClock(601_000L)
        )

        assertThat(hikes.reclaimOrphanedPhotos().getOrThrow()).isEqualTo(0)
        assertThat(launch.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(launch.storage.canRecoverCorruption()).isTrue()
        assertThat(snapshot()).isEqualTo(before)

        fileIo.documents[BACKUP_URI] = backup(hike("restored"))
        assertThat(recover(repository(launch))).isInstanceOf(LibraryRecoveryState.Ready::class.java)
        val retained = File(context.noBackupFilesDir, "library-recovery").listFiles()!!.single().resolve("originals")
        assertThat(retained.resolve("hike_photos/photo.jpeg").readBytes()).isEqualTo(ORIGINAL_PHOTO_BYTES)
        assertThat(retained.resolve("portable/${portable.name}").readBytes()).isEmpty()
        val next = openLibrary()
        assertThat(next.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        assertThat(next.portable.hikeDao().getAllFinishedHikes().map { it.id }).containsExactly("restored")
    }

    @Test
    fun restoresTheBackupAndPhotosForTheNextLaunchAndKeepsTheOriginals() = runTest {
        seedLibraryThenDamage(portable)
        val damagedBytes = portable.readBytes()
        fileIo.documents[BACKUP_URI] = backup(hike("restored", PHOTO_BYTES))
        val launch = openLibrary()
        val repository = repository(launch)

        assertThat(recover(repository)).isEqualTo(
            LibraryRecoveryState.Ready(
                LibraryBackupOutcome.Restored(restoredHikeCount = 1, alreadyPresentCount = 0, unreadableCount = 0)
            )
        )
        assertThat(launch.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(launch.portable.hikeDao().getAllFinishedHikes()).isEmpty()
        assertThat(repository.startRecovery(BACKUP_URI)).isFalse()
        val nextLaunch = openLibrary()

        assertThat(nextLaunch.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        assertThat(nextLaunch.portable.hikeDao().getAllFinishedHikes().map { it.id }).containsExactly("restored")
        assertThat(nextLaunch.local.hikeLocalStateDao().getByHikeId("restored")).isNotNull()
        val restoredPhoto = nextLaunch.portable.hikePhotoDao().getByHikeId("restored").single()
        assertThat(photos.resolve(restoredPhoto.toDomain().fileName).readBytes()).isEqualTo(PHOTO_BYTES)
        val retained = File(context.noBackupFilesDir, "library-recovery").listFiles()!!.single()
            .resolve("originals")
        assertThat(retained.resolve("portable/${portable.name}").readBytes()).isEqualTo(damagedBytes)
        assertThat(retained.resolve("hike_photos/photo.jpeg").readBytes()).isEqualTo(ORIGINAL_PHOTO_BYTES)
        assertThat(journal.readText()).isEqualTo("kept synthetic recording")

        val nextRepository = repository(nextLaunch)
        nextRepository.refreshRetainedLibrary()
        assertThat(nextRepository.retainedLibrary.value.hasFiles).isTrue()
        nextRepository.deleteRetainedLibrary()
        nextRepository.retainedLibrary.first { !it.isDeleting }

        assertThat(nextRepository.retainedLibrary.value.hasFiles).isFalse()
        assertThat(retained.exists()).isFalse()
        assertThat(photos.resolve(restoredPhoto.toDomain().fileName).readBytes()).isEqualTo(PHOTO_BYTES)
        assertThat(journal.readText()).isEqualTo("kept synthetic recording")
    }

    /** The launch that recovered the library stays a temporary one, whose readings delete no kept line. */
    @Test
    fun removingTheOriginalsRightAfterTheRecoveryTakesTheLinesOfTheirHikesAlong() = runTest {
        seedLibraryThenDamage(portable)
        lines.mkdirs()
        lines.resolve("original.line").writeText("where the original hike went")
        fileIo.documents[BACKUP_URI] = backup(hike("restored"))
        val launch = openLibrary()
        val repository = repository(launch)
        assertThat(recover(repository)).isInstanceOf(LibraryRecoveryState.Ready::class.java)
        assertThat(launch.storage.open()).isEqualTo(LibraryStorageState.TEMPORARY)
        assertThat(lines.listFiles()).hasLength(1)

        repository.deleteRetainedLibrary()
        repository.retainedLibrary.first { !it.isDeleting }

        assertThat(repository.retainedLibrary.value).isEqualTo(RetainedLibraryState())
        assertThat(lines.exists()).isFalse()
    }

    @Test
    fun linesThatCannotBeDeletedLeaveTheOriginalsToTryAgainWith() = runTest {
        seedLibraryThenDamage(portable)
        lines.mkdirs()
        lines.resolve("original.line").writeText("where the original hike went")
        fileIo.documents[BACKUP_URI] = backup(hike("restored"))
        val repository = repository(openLibrary())
        recover(repository)

        lines.setWritable(false)
        try {
            repository.deleteRetainedLibrary()
            repository.retainedLibrary.first { !it.isDeleting }
            assertThat(repository.retainedLibrary.value)
                .isEqualTo(RetainedLibraryState(hasFiles = true, deleteFailed = true))
        } finally {
            lines.setWritable(true)
        }
        runCurrent()

        repository.deleteRetainedLibrary()
        repository.retainedLibrary.first { !it.isDeleting }
        assertThat(repository.retainedLibrary.value).isEqualTo(RetainedLibraryState())
        assertThat(lines.exists()).isFalse()
    }

    @Test
    fun localCorruptionLeavesHealthyPortableHikesAndTheirPhotosInTheRecoveredLibrary() = runTest {
        seedLibraryThenDamage(local)
        fileIo.documents[BACKUP_URI] = backup(hike("restored"))
        val launch = openLibrary()

        assertThat(recover(repository(launch))).isInstanceOf(LibraryRecoveryState.Ready::class.java)
        val next = openLibrary()
        assertThat(next.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        assertThat(next.portable.hikeDao().getAllFinishedHikes().map { it.id }).containsExactly("original", "restored")
        assertThat(photos.resolve("photo.jpeg").readBytes()).isEqualTo(ORIGINAL_PHOTO_BYTES)
    }

    @Test
    fun portableCorruptionPreservesTrailMakerStateAndHealthConnectLinksWithoutReplayingWrites() = runTest {
        val draft = TrailDraftEntity(
            draftJson = """{"waypoints":[{"id":"draft-stop","latitude":1.0,"longitude":2.0}]}""",
            updatedAtEpochMillis = 123
        )
        val recent = TrailStopRecentEntity(
            id = "recent",
            name = "Trailhead",
            subtitle = "",
            latitude = 1.0,
            longitude = 2.0,
            usedAtEpochMillis = 123
        )
        val filing = HealthConnectExportEntity(hikeId = "restored", version = 456, isOwed = true, wasAsked = true)
        seedLibraryThenDamage(portable) { localDatabase ->
            localDatabase.trailDraftDao().upsert(draft)
            localDatabase.trailStopRecentDao().upsert(recent)
            localDatabase.healthConnectExportDao().upsert(filing)
        }
        val localBefore = local.readBytes()
        fileIo.documents[BACKUP_URI] = backup(hike("restored"))
        val launch = openLibrary()

        assertThat(recover(repository(launch))).isInstanceOf(LibraryRecoveryState.Ready::class.java)
        val next = openLibrary()
        assertThat(next.storage.open()).isEqualTo(LibraryStorageState.DURABLE)
        assertThat(next.local.trailDraftDao().getDraft()).isEqualTo(draft)
        assertThat(next.local.trailStopRecentDao().getAll()).containsExactly(recent)
        assertThat(next.local.hikeLocalStateDao().getAll().map { it.hikeId }).containsExactly("restored")
        val exports = next.local.healthConnectExportDao()
        assertThat(exports.getOwed()).isEmpty()
        assertThat(exports.getByHikeId("restored")).isEqualTo(filing.copy(isOwed = false))
        val retained = File(context.noBackupFilesDir, "library-recovery").listFiles()!!.single()
        assertThat(retained.resolve("originals/local/${local.name}").readBytes()).isEqualTo(localBefore)
    }

    @Test
    fun unreadableEmptyAndPartiallyInvalidBackupsLeaveOriginalsByteForByte() = runTest {
        seedLibraryThenDamage(portable)
        val launch = openLibrary()
        assertThat(launch.storage.canRecoverCorruption()).isTrue()
        val repository = repository(launch)
        val originals = snapshot()
        val invalidRoute = hike("invalid", route = listOf(ArchivedRoutePoint(100.0, 0.0)))
        val cases = listOf(
            byteArrayOf(1, 2, 3) to LibraryBackupFailure.NOT_A_BACKUP,
            backup() to LibraryBackupFailure.UNREADABLE,
            backup(hike("restored", PHOTO_BYTES), invalidRoute) to LibraryBackupFailure.UNREADABLE
        )
        for ((bytes, reason) in cases) {
            fileIo.documents[BACKUP_URI] = bytes
            assertThat(recover(repository)).isEqualTo(LibraryRecoveryState.Failed(reason))
            assertThat(snapshot()).isEqualTo(originals)
            assertThat(launch.recovery?.hasRetainedLibrary()).isFalse()
        }
    }

    @Test
    fun aFileProviderThatFailsLeavesTheOriginalsAndTheNextTryCanStart() = runTest {
        seedLibraryThenDamage(portable)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = repository(
            openLibrary(),
            AndroidLibraryArchiveFileIo(context, dispatcher, ExportDocumentWriter(context, dispatcher))
        )
        val originals = snapshot()
        val resolver = shadowOf(context.contentResolver)
        for (failure in TestDocumentsProvider.failures()) {
            resolver.registerInputStreamSupplier(Uri.parse(BACKUP_URI)) { throw failure }

            assertThat(recover(repository)).isEqualTo(LibraryRecoveryState.Failed(LibraryBackupFailure.UNREADABLE))

            assertThat(snapshot()).isEqualTo(originals)
        }

        resolver.registerInputStreamSupplier(Uri.parse(BACKUP_URI)) { backup(hike("restored")).inputStream() }
        assertThat(recover(repository)).isInstanceOf(LibraryRecoveryState.Ready::class.java)
    }

    /** Both use one folder, and the launch's own look at what an earlier process left can come at any time. */
    @Test
    fun whatARecoveryStagesIsNotClearedAsLeftByAnEarlierProcess() = runTest {
        seedLibraryThenDamage(portable)
        fileIo.documents[BACKUP_URI] = backup(hike("restored"))
        val hasStaged = CompletableDeferred<Unit>()
        val mayGoOn = CompletableDeferred<Unit>()
        val slowProvider = object : LibraryArchiveFileIo by fileIo {
            override suspend fun <T> read(uriString: String, block: suspend (java.io.InputStream) -> T): T {
                hasStaged.complete(Unit)
                mayGoOn.await()
                return fileIo.read(uriString, block)
            }
        }
        val repository = repository(openLibrary(), slowProvider)
        assertThat(repository.startRecovery(BACKUP_URI)).isTrue()
        hasStaged.await()

        repository.checkUnfinished()
        runCurrent()
        mayGoOn.complete(Unit)

        assertThat(repository.recoveryState.first { it != LibraryRecoveryState.Restoring })
            .isInstanceOf(LibraryRecoveryState.Ready::class.java)
    }

    @Test
    fun cancelledReadLeavesEveryOriginalInPlace() = runTest {
        seedLibraryThenDamage(portable)
        val launch = openLibrary()
        assertThat(launch.storage.canRecoverCorruption()).isTrue()
        val originals = snapshot()
        val cancelledProvider = object : LibraryArchiveFileIo by fileIo {
            override suspend fun <T> read(uriString: String, block: suspend (java.io.InputStream) -> T): T =
                throw CancellationException("Synthetic cancellation while the document provider reads")
        }
        val repository = repository(launch, cancelledProvider)

        assertThat(repository.startRecovery(BACKUP_URI)).isTrue()
        repository.recoveryState.first { it == LibraryRecoveryState.Idle }

        assertThat(snapshot()).isEqualTo(originals)
        assertThat(launch.recovery?.hasRetainedLibrary()).isFalse()
    }

    private fun snapshot() = (listOf(portable, local, journal) + photos.walkTopDown().filter { it.isFile })
        .associate { it.path to it.readBytes().toList() }

    private companion object {
        val PHOTO_BYTES by lazy { SeededPhotoGenerator.generateJpeg(2) }
    }
}
