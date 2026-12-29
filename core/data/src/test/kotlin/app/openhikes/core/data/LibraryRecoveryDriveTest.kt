package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.database.entity.PendingDriveCheckpoint
import app.openhikes.core.model.DriveConnection
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryRecoveryState
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class LibraryRecoveryDriveTest : LibraryRecoveryFixture() {
    private val connection = DriveConnection(files.account, "kept-writer")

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

        closeThenDamage(second.db, local)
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
    fun portableRecoveryCanProveTheFirstSendFromItsCheckpointAndAPeerSuccessor() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val original = Phone(dispatcher, codec, openLibrary())
        original.seed()
        files.afterCreate = { throw IOException("Lost reply") }
        original.expectSyncRetry()
        files.afterCreate = {}
        assertThat(repository(original.db).backUp(BACKUP_URI)).isEqualTo(LibraryBackupOutcome.BackedUp(1, 0))
        closeThenDamage(original.db, portable)
        val peer = phone()
        peer.sync()
        peer.places.deleteById("hill", "spring")
        peer.sync()
        val latest = remote()
        assertThat(latest.hike?.places).isEmpty()

        assertThat(recover(repository(openLibrary()))).isInstanceOf(LibraryRecoveryState.Ready::class.java)
        val restored = Phone(dispatcher, codec, openLibrary())
        val revision = checkNotNull(restored.db.portable.hikeRevisionDao().get("hill"))
        assertThat(revision.appliedRevision).isEqualTo("recovered:" + revision.revision)
        repeat(2) { restored.sync(connection) }
        assertThat(restored.read()).isEqualTo(latest.hike)
        assertThat(remote()).isEqualTo(latest)
        assertThat(files.uploads).isEqualTo(2)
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
        closeThenDamage(original.db, damaged)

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
}
