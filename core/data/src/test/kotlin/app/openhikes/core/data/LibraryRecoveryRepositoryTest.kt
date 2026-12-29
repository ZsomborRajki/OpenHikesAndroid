package app.openhikes.core.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPhoto
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveWriteResult
import app.openhikes.core.common.backup.LibraryArchiveWriter
import app.openhikes.core.common.storage.LibraryStorageState
import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.database.MigrationPolicy
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.entity.HealthConnectExportEntity
import app.openhikes.core.database.entity.PendingDriveCheckpoint
import app.openhikes.core.database.entity.TrailDraftEntity
import app.openhikes.core.database.entity.TrailStopRecentEntity
import app.openhikes.core.model.DriveConnection
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryRecoveryState
import app.openhikes.core.model.RetainedLibraryState
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class LibraryRecoveryRepositoryTest : RoomDriveFixture() {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val portable = context.getDatabasePath(OpenHikesDatabases.PORTABLE_DB_NAME)
    private val local = File(context.noBackupFilesDir, OpenHikesDatabases.LOCAL_DB_NAME)
    private val photos = File(context.noBackupFilesDir, HikePhotoStore.DIRECTORY_NAME)
    private val lines = File(context.noBackupFilesDir, KeptLibraryLines.DIRECTORY_NAME)
    private val journal = File(context.noBackupFilesDir, "recording/recording.json")
    private val fileIo = InMemoryLibraryArchiveFileIo()
    private val libraries = mutableListOf<OpenHikesDatabases>()
    private val connection = DriveConnection(files.account, "kept-writer")

    @After
    fun closeLibraries() {
        libraries.forEach {
            it.portable.close()
            it.local.close()
        }
    }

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
    fun recoveringAnOlderBackupReadsTheNewerDriveWalkAndRenameBeforeSyncingAgain() = runTest {
        val restored = recoverAfterDriveChange {
            walks.insert(walk("later"))
            hikes.updateCustomName("hill", "New name")
        }
        val latest = checkNotNull(remote().hike)
        assertThat(latest.walks.map { it.id }).containsExactly("outing", "later")
        restored.sync(connection)
        assertThat(files.reads).hasSize(1)
        assertThat(restored.read()).isEqualTo(latest)
        assertThat(remote().hike).isEqualTo(latest)
        assertThat(files.uploads).isEqualTo(2)

        restored.hikes.updateCustomName("hill", "Next edit")
        restored.sync(connection)
        restored.sync(connection)
        assertThat(remote().hike).isEqualTo(latest.copy(customName = "Next edit"))
        assertThat(restored.read()).isEqualTo(remote().hike)
        assertThat(files.reads).hasSize(1)
    }

    @Test
    fun recoveryCannotBringBackADeletedPlace() = runTest {
        verifyDivergence { places.deleteById("hill", "spring") }
    }

    @Test
    fun recoveryCannotCompeteWithANewerNote() = runTest {
        verifyDivergence { places.updateDetails("spring", "Spring", null, "Water here") }
    }

    @Test
    fun recoveryCannotBringBackAWalkOmittedFromAReplacementHike() = runTest {
        verifyDivergence {
            hikes.deleteHikeById("hill")
            sync(connection)
            seed(trail.copy(walks = emptyList()))
            walks.insert(walk("replacement"))
        }
    }

    @Test
    fun recoveryKeepsAnUnsentPlaceDeletionEvenWhenDriveContainsEveryRemainingValue() = runTest {
        verifyDivergence(beforeSync = { places.deleteById("hill", "spring") }) {
            walks.insert(walk("later"))
        }
    }

    @Test
    fun losingOnlyLocalStorageStillDeletesTheRenameInsideADriveMerge() = runTest {
        val first = phone()
        first.seed()
        first.sync()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val second = Phone(dispatcher, codec, openLibrary())
        second.sync(connection)
        first.hikes.deleteHikeById("hill")
        second.hikes.updateCustomName("hill", "Summit")
        files.beforeCreate = {
            files.beforeCreate = {}
            second.sync(connection)
        }
        first.sync()
        second.hikes.deleteHikeById("hill")
        val deletion = checkNotNull(second.db.portable.hikeRevisionDao().get("hill"))
        assertThat(deletion.deleted).isTrue()
        first.sync()
        assertThat(remote().hike?.customName).isEqualTo("Summit")

        second.db.portable.close()
        second.db.local.close()
        libraries.remove(second.db)
        RandomAccessFile(local, "rw").use { it.write(ByteArray(16) { 0x5A }) }
        fileIo.documents[BACKUP_URI] = backup(hike("unrelated"))
        assertThat(recover(repository(openLibrary()))).isInstanceOf(LibraryRecoveryState.Ready::class.java)
        val restored = Phone(dispatcher, codec, openLibrary())
        assertThat(restored.db.portable.hikeRevisionDao().get("hill")).isEqualTo(deletion)
        assertThat(restored.db.local.driveCheckpointDao().forAccount(files.account.id)).isEmpty()
        restored.sync(connection)
        assertThat(restored.read()).isNull()
        first.sync()
        assertThat(first.read()).isNull()
        val hill = files.records.entries.single { it.key.hikeId == "hill" }
        assertThat(codec.decode("hill", hill.value).hike).isNull()
    }

    @Test
    fun unreadableCheckpointsSurvivePortableRecoveryUntilDriveConfirmsTheCopy() = runTest {
        val source = phone()
        source.seed()
        source.sync()
        val valid = source.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        val inactive = valid.copy(accountId = "inactive", versionJson = "{")
        val pending = valid.copy(versionJson = """{"unknown":1}""")
        seedLibraryThenDamage(portable) { database ->
            val checkpoints = database.driveCheckpointDao()
            checkpoints.save(inactive)
            checkpoints.save(valid.copy(accountId = "known"))
            checkpoints.prepare(PendingDriveCheckpoint(pending.copy(accountId = "known")))
            checkpoints.prepare(PendingDriveCheckpoint(pending))
        }
        fileIo.documents[BACKUP_URI] = backup(trail to null)
        assertThat(recover(repository(openLibrary()))).isInstanceOf(LibraryRecoveryState.Ready::class.java)
        val restored = Phone(StandardTestDispatcher(testScheduler), codec, openLibrary())
        val saved = restored.db.local.driveCheckpointDao()
        assertThat(saved.pending()).isEmpty()
        assertThat(saved.forAccount("known"))
            .containsExactly(valid.copy(accountId = "known", revision = "", fileId = ""))
        assertThat(saved.forAccount("inactive")).containsExactly(inactive.copy(revision = "", fileId = ""))
        assertThat(saved.forAccount(files.account.id)).containsExactly(pending.copy(revision = "", fileId = ""))

        val listing = files.records.toMap()
        files.records.clear()
        repeat(2) { restored.expectSyncRetry() }
        assertThat(files.records).isEmpty()
        files.records.putAll(listing)
        restored.sync(connection)
        val repaired = saved.forAccount(files.account.id).single()
        assertThat(repaired.revision).isNotEmpty()
        assertThat(repaired).isEqualTo(valid.copy(revision = repaired.revision))
        restored.sync(connection)
        assertThat(files.reads).containsExactly(listing.keys.single())
        assertThat(files.uploads).isEqualTo(1)
    }

    @Test
    fun aPartialListingCannotTurnAnArchiveIntoAWriterConcurrentWithAnotherPhonesDeletion() = runTest {
        val restored = recoverAfterDriveChange {}
        val peer = phone()
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        verifyRecoveryDefersAfterGap(restored, emptyMap())
    }

    @Test
    fun portableRecoveryRejectsTheOriginalAloneAfterSyncingAPlaceRemoval() = runTest {
        var original = emptyMap<DriveFile, ByteArray>()
        val restored = recoverAfterDriveChange {
            original = files.records.toMap()
            places.deleteById("hill", "spring")
        }
        verifyRecoveryDefersAfterGap(restored, original)
    }

    private suspend fun verifyRecoveryDefersAfterGap(restored: Phone, original: Map<DriveFile, ByteArray>) {
        val latest = files.records.toMap()
        restored.rejectIncompleteListing(emptyMap())
        if (original.isNotEmpty()) restored.rejectIncompleteListing(original)
        restored.rejectIncompleteListing(latest)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aReceiptBeforeTheRecoveryMarkerRequiresTheKnownWalkOrItsSuccessor() = runTest {
        var original = emptyMap<DriveFile, ByteArray>()
        val restored = recoverAfterDriveChange(damaged = local, beforeDamage = { hikes.deleteHikeById("hill") }) {
            original = files.records.toMap()
            walks.insert(walk("later"))
        }
        val peer = phone()
        peer.sync()
        peer.walks.insert(walk("newest"))
        peer.sync()
        val latest = files.records.toMap()
        restored.rejectIncompleteListing(emptyMap())
        restored.rejectIncompleteListing(original)
        files.records.clear()
        files.records.putAll(latest)
        repeat(2) { restored.sync(connection) }
        assertThat(restored.read()).isEqualTo(peer.read())
        assertThat(files.uploads).isEqualTo(3)
    }

    private suspend fun Phone.rejectIncompleteListing(listing: Map<DriveFile, ByteArray>) {
        val localCopy = checkNotNull(read())
        val revision = db.portable.hikeRevisionDao().get("hill")
        files.records.clear()
        files.records.putAll(listing)
        repeat(2) {
            expectSyncRetry()
            assertThat(files.records).isEqualTo(listing)
            assertThat(read()).isEqualTo(localCopy)
            assertThat(db.portable.hikeRevisionDao().get("hill")).isEqualTo(revision)
        }
    }

    @Test
    fun aFirstSendThatFailedBeforeCreationCanRetryAfterPortableRecovery() = runTest {
        val source = phone()
        source.seed()
        files.beforeCreate = { throw IOException("Offline") }
        source.expectRetry()
        files.beforeCreate = {}
        val attempt = source.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        seedLibraryThenDamage(portable) { it.driveCheckpointDao().save(attempt) }
        fileIo.documents[BACKUP_URI] = backup(trail to null)
        assertThat(recover(repository(openLibrary()))).isInstanceOf(LibraryRecoveryState.Ready::class.java)
        val restored = Phone(StandardTestDispatcher(testScheduler), codec, openLibrary())
        repeat(2) { restored.sync(connection) }
        assertThat(remote().hike).isEqualTo(restored.read())
        assertThat(files.uploads).isEqualTo(1)
    }

    @Test
    fun portableRecoveryCannotPublishOverADeletionMissingFromTheListing() = runTest {
        verifyMissingDeletion(loseReply = false)
    }

    @Test
    fun portableRecoveryCannotPublishOverADeletionWhoseReplyWasLost() = runTest {
        verifyMissingDeletion(loseReply = true)
    }

    private suspend fun Phone.expectSyncRetry() {
        val failure = runCatching { sync(connection) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
    }

    private suspend fun TestScope.verifyMissingDeletion(loseReply: Boolean) {
        val restored = recoverAfterDriveChange(loseReply = loseReply) { hikes.deleteHikeById("hill") }
        val copy = checkNotNull(restored.read())
        val records = files.records.toMap()
        assertThat(records.values.map { codec.decode("hill", it).hike }).contains(null)
        files.records.clear()
        repeat(2) {
            restored.expectSyncRetry()
            assertThat(files.records).isEmpty()
        }
        files.records.putAll(records)
        repeat(2) {
            restored.expectSyncRetry()
            assertThat(files.records).isEqualTo(records)
        }
        assertThat(files.uploads).isEqualTo(2)
        assertThat(restored.read()).isEqualTo(copy)
    }

    @Test
    fun aFirstUploadToAnEmptyDriveStillPublishesAnOrdinaryHikeAfterRecovery() = runTest {
        seedLibraryThenDamage(portable)
        fileIo.documents[BACKUP_URI] = backup(hike("restored"))
        assertThat(recover(repository(openLibrary()))).isInstanceOf(LibraryRecoveryState.Ready::class.java)
        val restored = Phone(StandardTestDispatcher(testScheduler), codec, openLibrary())
        restored.seed()
        restored.sync(connection)
        restored.sync(connection)
        val hill = files.records.entries.single { it.key.hikeId == "hill" }
        assertThat(codec.decode("hill", hill.value).hike).isEqualTo(restored.read())
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun recoveringOnlyLocalStorageCannotPublishAnArchivedHikeOverItsPortableDeletion() = runTest {
        val restored = recoverAfterDriveChange(damaged = local) { hikes.deleteHikeById("hill") }
        val deletion = remote()
        assertThat(deletion.hike).isNull()
        repeat(2) {
            val failure = runCatching { restored.sync(connection) }.exceptionOrNull()
            assertThat(files.uploads).isEqualTo(2)
            assertThat(remote()).isEqualTo(deletion)
            assertThat(failure).isInstanceOf(IOException::class.java)
        }
        assertThat(restored.read()).isNotNull()
    }

    private suspend fun TestScope.verifyDivergence(
        beforeSync: suspend Phone.() -> Unit = {},
        change: suspend Phone.() -> Unit
    ) {
        val restored = recoverAfterDriveChange(change = change)
        restored.beforeSync()
        val cloud = remote()
        val localCopy = restored.read()
        val uploads = files.uploads
        repeat(2) {
            val failure = runCatching { restored.sync(connection) }.exceptionOrNull()
            assertThat(failure).isInstanceOf(IOException::class.java)
            assertThat(remote()).isEqualTo(cloud)
            assertThat(restored.read()).isEqualTo(localCopy)
            assertThat(files.uploads).isEqualTo(uploads)
        }
    }

    private suspend fun TestScope.recoverAfterDriveChange(
        damaged: File = portable,
        loseReply: Boolean = false,
        beforeDamage: suspend Phone.() -> Unit = {},
        change: suspend Phone.() -> Unit
    ): Phone {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val original = Phone(dispatcher, codec, openLibrary())
        original.seed()
        original.sync(connection)
        assertThat(repository(original.db).backUp(BACKUP_URI)).isEqualTo(LibraryBackupOutcome.BackedUp(1, 0))
        original.change()
        if (loseReply) {
            files.afterCreate = { throw IOException("Lost reply") }
            original.expectSyncRetry()
            files.afterCreate = {}
        } else {
            original.sync(connection)
        }
        original.beforeDamage()
        val before = checkNotNull(original.db.portable.hikeRevisionDao().get("hill"))
        val receipt = checkNotNull(before.appliedRevision)
        val checkpoints = original.db.local.driveCheckpointDao()
        val previous = checkpoints.forAccount(files.account.id).single()
        val pending = previous.copy(accountId = "other", revision = "interrupted")
        checkpoints.prepare(PendingDriveCheckpoint(pending))
        original.db.portable.close()
        original.db.local.close()
        libraries.remove(original.db)
        RandomAccessFile(damaged, "rw").use { it.write(ByteArray(16) { 0x5A }) }

        assertThat(recover(repository(openLibrary()))).isInstanceOf(LibraryRecoveryState.Ready::class.java)
        val restored = Phone(dispatcher, codec, openLibrary())
        assertThat(restored.walks.getByHikeId("hill").single().id).isEqualTo("outing")
        val revision = checkNotNull(restored.db.portable.hikeRevisionDao().get("hill"))
        val marker = "recovered:" + revision.revision
        assertThat(revision.appliedRevision).isEqualTo(if (damaged == portable) marker else "$marker\n$receipt")
        val saved = restored.db.local.driveCheckpointDao()
        val retained = saved.forAccount(files.account.id)
        if (damaged == portable) {
            assertThat(retained).containsExactly(previous.copy(revision = "", fileId = ""))
            assertThat(saved.forAccount("other")).containsExactly(pending.copy(revision = "", fileId = ""))
        } else {
            assertThat(retained).isEmpty()
            assertThat(saved.forAccount("other")).isEmpty()
        }
        assertThat(saved.pending()).isEmpty()
        return restored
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

    private suspend fun TestScope.seedLibraryThenDamage(
        file: File,
        seedLocal: suspend (OpenHikesLocalDatabase) -> Unit = {}
    ) {
        val library = openLibrary()
        fileIo.documents[BACKUP_URI] = backup(hike("original", ORIGINAL_PHOTO_BYTES))
        assertThat(repository(library).restore(BACKUP_URI)).isInstanceOf(LibraryBackupOutcome.Restored::class.java)
        seedLocal(library.local)
        library.portable.close()
        library.local.close()
        libraries.remove(library)
        RandomAccessFile(file, "rw").use { it.write(ByteArray(16) { 0x5A }) }
        journal.parentFile?.mkdirs()
        journal.writeText("kept synthetic recording")
    }

    private fun TestScope.openLibrary(): OpenHikesDatabases = OpenHikesDatabases.onDisk(
        context,
        MigrationPolicy.KEEP_UNMIGRATABLE,
        StandardTestDispatcher(testScheduler)
    ).also(libraries::add)

    private fun TestScope.repository(
        library: OpenHikesDatabases,
        documents: LibraryArchiveFileIo = fileIo
    ): DefaultLibraryBackupRepository {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val database = library.portable
        return DefaultLibraryBackupRepository(
            context = context,
            database = database,
            hikeDao = database.hikeDao(),
            trailPointDao = database.trailPointDao(),
            hikeWalkDao = database.hikeWalkDao(),
            hikePhotoDao = database.hikePhotoDao(),
            hikeLocalStateDao = library.local.hikeLocalStateDao(),
            photoStore = DiskHikePhotoStore(photos, dispatcher, dispatcher),
            fileIo = documents,
            clock = TestClock(0),
            applicationScope = this,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            libraryStorage = library.storage,
            recoveryDatabases = library,
            keptLines = KeptLibraryLines(lines, library.storage, dispatcher)
        )
    }

    private suspend fun recover(repository: LibraryBackupRepository): LibraryRecoveryState {
        assertThat(repository.startRecovery(BACKUP_URI)).isTrue()
        return repository.recoveryState.first { it != LibraryRecoveryState.Restoring }
    }

    private fun snapshot() = (listOf(portable, local, journal) + photos.walkTopDown().filter { it.isFile })
        .associate { it.path to it.readBytes().toList() }

    private fun hike(
        id: String,
        photo: ByteArray? = null,
        route: List<ArchivedRoutePoint> = listOf(ArchivedRoutePoint(1.0, 2.0), ArchivedRoutePoint(1.0, 2.001))
    ) = ArchivedHike(
        id = id,
        title = id,
        distanceMeters = 120.0,
        dateEpochMillis = 1000,
        route = route,
        photos = if (photo == null) {
            emptyList()
        } else {
            listOf(ArchivedPhoto(id = "photo", capturedAtEpochMillis = 1000, file = "photos/1.jpg"))
        }
    ) to photo

    private fun backup(vararg hikes: Pair<ArchivedHike, ByteArray?>): ByteArray {
        val bytes = ByteArrayOutputStream()
        LibraryArchiveWriter(bytes).use { writer ->
            assertThat(writer.writeManifest(LibraryArchiveManifest(createdAtEpochMillis = 0, hikeCount = hikes.size)))
                .isNull()
            for ((hike, photo) in hikes) writer.writeHike(hike) { photo?.inputStream() }
            assertThat(writer.writeCompletion()).isInstanceOf(LibraryArchiveWriteResult.Completed::class.java)
        }
        return bytes.toByteArray()
    }

    private companion object {
        const val BACKUP_URI = "content://picked/recovery.zip"
        val ORIGINAL_PHOTO_BYTES by lazy { SeededPhotoGenerator.generateJpeg(1) }
        val PHOTO_BYTES by lazy { SeededPhotoGenerator.generateJpeg(2) }
    }
}
