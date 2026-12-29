package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.LibraryArchiveCodec
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.StagedArchiveHike
import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.database.entity.DriveCheckpointEntity
import app.openhikes.core.model.DriveConnection
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.testing.EnglishHikeTitleWords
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

/** A recovery by an older app copied an archive without receipts, leaving the other database intact. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveLegacyRecoveryTest : RoomDriveFixture() {
    @Test
    fun anOrdinaryImportCanPublishToAnEmptyAccount() = runTest {
        val fresh = phone()
        assertThat(importBackup(fresh).restoredHikeCount).isEqualTo(1)
        repeat(2) { fresh.sync() }
        assertThat(remote().hike).isEqualTo(fresh.read())
        assertThat(files.uploads).isEqualTo(1)
    }

    @Test
    fun anOrdinaryRestoreBeforeUpgradeBackfillWaitsForItsMissingDeletion() = runTest {
        val witness = legacyWitness()
        assertThat(importBackup(witness).restoredHikeCount).isEqualTo(1)
        waitForDeletion(witness)
    }

    @Test
    fun aDeliberateRestoreWaitsForItsMissingDeletionBeforeFirstUpload() = runTest {
        val witness = recoveringOverDeletion()
        assertThat(importBackup(witness).restoredHikeCount).isEqualTo(1)
        waitForDeletion(witness)
    }

    @Test
    fun aRestoreRetryWaitsForItsMissingDeletionEvenWithAnAttemptCheckpoint() = runTest {
        val witness = recoveringOverDeletion()
        interruptRestore(witness)
        waitForDeletion(witness)
    }

    @Test
    fun aRestoreRetryWaitsForItsMissingDeletionAfterCheckpointLoss() = runTest {
        val witness = recoveringOverDeletion()
        interruptRestore(witness)
        witness.loseCheckpoints()
        waitForDeletion(witness)
    }

    @Test
    fun anOrdinaryRestoreAfterALostDeletionReplyWaitsForThatExactDeletion() = runTest {
        val (original, _) = restoreAfterLostDeletionReply()
        waitForDeletion(original)
    }

    @Test
    fun anOrdinaryRestoreAfterALostDeletionReplyCannotAdvanceAnotherPhonesLaterDeletion() = runTest {
        val (original, other) = restoreAfterLostDeletionReply()
        assertThat(importBackup(other).restoredHikeCount).isEqualTo(1)
        other.sync()
        other.hikes.deleteHikeById("hill")
        other.sync()
        val latest = remote()
        val local = checkNotNull(original.read())
        assertThat(latest.hike).isNull()
        repeat(2) { original.expectRetry() }
        assertThat(original.read()).isEqualTo(local)
        assertThat(remote()).isEqualTo(latest)
        assertThat(files.uploads).isEqualTo(4)
    }

    @Test
    fun aRetryAfterVerifyingALostDeletionReplyStillRequiresTheSameDeletion() = runTest {
        val (original, _) = restoreAfterLostDeletionReply()
        files.beforeCreate = { throw IOException("No connection") }
        original.expectRetry()
        files.beforeCreate = {}
        verifyNewerDeletionSurvives(original)
    }

    @Test
    fun aRestoreAfterALostDeletionReplyCanAlsoLoseItsOwnReply() = runTest {
        val (original, _) = restoreAfterLostDeletionReply()
        files.afterCreate = { throw IOException("Lost restore reply") }
        original.expectRetry()
        files.afterCreate = {}
        original.loseCheckpoints()
        repeat(2) { original.sync() }
        assertThat(remote().hike).isEqualTo(checkNotNull(original.read()))
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aLostDeletionReplySurvivesCheckpointLossAndAnOlderArchive() = runTest {
        val original = loseDeletionCheckpoint()
        val older = trail.copy(route = trail.route.take(2))
        assertThat(importBackup(original, archive = older).restoredHikeCount).isEqualTo(1)
        waitForDeletion(original)
    }

    @Test
    fun aRecoveredCopyCannotUseTheLostReplyUntilDeletedAndDeliberatelyRestored() = runTest {
        val original = loseDeletionCheckpoint()
        val older = trail.copy(route = trail.route.take(2))
        assertThat(importBackup(original, recovering = true, archive = older).restoredHikeCount).isEqualTo(1)
        verifyRecoveryDefers(original)
        original.hikes.deleteHikeById("hill")
        restoreAndSync(original)
    }

    @Test
    fun aMatchingArchiveCannotFollowANewerDeletionAfterLosingTheReplyAndCheckpoint() = runTest {
        val original = loseDeletionCheckpoint()
        assertThat(importBackup(original).restoredHikeCount).isEqualTo(1)
        verifyNewerDeletionSurvives(original)
    }

    @Test
    fun losingTheDeletionRetryReplyAfterAnUnacknowledgedEditStillRequiresItsExactFile() = runTest {
        val (original, other) = paired()
        original.hikes.updateCustomName("hill", "Morning")
        files.afterCreate = { throw IOException("Lost edit reply") }
        original.expectRetry()
        files.afterCreate = {}
        other.sync()
        original.loseCheckpoints()
        original.hikes.deleteHikeById("hill")
        files.beforeCreate = { throw IOException("Offline") }
        original.expectRetry()
        files.beforeCreate = {}
        original.loseCheckpoints()
        files.afterCreate = { throw IOException("Lost deletion reply") }
        original.expectRetry()
        files.afterCreate = {}
        other.sync()
        assertThat(remote().hike).isNull()
        original.loseCheckpoints()
        assertThat(importBackup(original).restoredHikeCount).isEqualTo(1)
        waitForDeletion(original)
    }

    @Test
    fun aProposedDeletionBelongsOnlyToTheAccountThatSentIt() = runTest {
        val original = loseDeletionCheckpoint()
        assertThat(importBackup(original).restoredHikeCount).isEqualTo(1)
        val other = DriveConnection(files.account.copy(id = "other"), "other-writer")
        assertThat(runCatching { original.sync(other) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(remote().hike).isNull()
        val deletion = files.records.toMap()
        files.records.clear()
        original.sync(other)
        assertThat(remote().hike).isEqualTo(original.read())
        files.records.clear()
        original.expectRetry()
        assertThat(files.records).isEmpty()
        files.records.putAll(deletion)
        original.sync(DriveConnection(files.account, "new-writer"))
        assertThat(remote().hike).isEqualTo(original.read())
    }

    @Test
    fun aLostReplyToAJoinOfTwoDeletionsRemembersTheDeletionActuallySent() = runTest {
        val (original, other) = paired()
        other.hikes.deleteHikeById("hill")
        other.sync()
        loseDeletionReply(original, other)
        original.loseCheckpoints()
        assertThat(importBackup(original).restoredHikeCount).isEqualTo(1)
        waitForDeletion(original)
    }

    @Test
    fun aDeletionSentFromACheckpointAfterReceiptEvictionSurvivesItsLoss() = runTest {
        val (original, other) = paired()
        val firstAccount = files.records.toMap()
        repeat(8) {
            files.records.clear()
            original.sync(DriveConnection(files.account.copy(id = "account-$it"), "writer-$it"))
        }
        files.records.clear()
        files.records.putAll(firstAccount)
        loseDeletionReply(original, other)
        original.loseCheckpoints()
        assertThat(importBackup(original).restoredHikeCount).isEqualTo(1)
        waitForDeletion(original)
    }

    private suspend fun TestScope.loseDeletionCheckpoint(): Phone {
        val (original, other) = paired()
        loseDeletionReply(original, other)
        original.loseCheckpoints()
        return original
    }

    private suspend fun TestScope.restoreAfterLostDeletionReply(): Pair<Phone, Phone> {
        val (original, other) = paired()
        loseDeletionReply(original, other)
        assertThat(importBackup(original).restoredHikeCount).isEqualTo(1)
        return original to other
    }

    private suspend fun loseDeletionReply(original: Phone, other: Phone) {
        original.hikes.deleteHikeById("hill")
        files.afterCreate = { throw IOException("Lost reply") }
        original.expectRetry()
        files.afterCreate = {}
        other.sync()
        assertThat(remote().hike).isNull()
    }

    private suspend fun waitForDeletion(witness: Phone) {
        val deletion = files.records.toMap()
        val uploads = files.uploads
        val local = checkNotNull(witness.read())
        files.records.clear()
        repeat(2) { witness.expectRetry() }
        assertThat(files.records).isEmpty()
        assertThat(witness.read()).isEqualTo(local)
        files.records.putAll(deletion)
        repeat(2) { witness.sync() }
        assertThat(remote().hike).isEqualTo(local)
        assertThat(files.uploads).isEqualTo(uploads + 1)
    }

    @Test
    fun firstSyncAfterUpgradeRemembersAnEarlierDeletionBeforeAnOrdinaryRestore() = runTest {
        val upgraded = legacyWitness()
        upgraded.sync()
        assertThat(upgraded.db.portable.hikeRevisionDao().get("hill")?.appliedRevision).isNotNull()
        assertThat(upgraded.read()).isNull()
        files.reads.clear()
        upgraded.sync()
        assertThat(files.reads).isEmpty()
        restoreAndSync(upgraded)
    }

    @Test
    fun ordinaryRestoreBeforeFirstSyncAfterUpgradeCanAdvanceAnEarlierDeletion() = runTest {
        restoreAndSync(legacyWitness())
    }

    @Test
    fun anOrdinaryImportThatSkipsAnUnmarkedHikeCannotAuthorizeItsUpload() = runTest {
        val upgraded = legacyWitness()
        upgraded.seed()
        upgraded.hikes.updateCustomName("hill", "Offline")
        upgraded.places.deleteById("hill", "spring")
        assertThat(importBackup(upgraded).alreadyPresentCount).isEqualTo(1)
        repeat(2) { upgraded.expectRetry() }
        assertThat(upgraded.read()?.customName).isEqualTo("Offline")
        assertThat(upgraded.places.getById("spring")).isNull()
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun anOrdinaryImportCannotAdvanceANewerDeletionThePhoneNeverSaw() = runTest {
        val upgraded = legacyWitness()
        assertThat(importBackup(upgraded).restoredHikeCount).isEqualTo(1)
        val newer = DriveHike.changed("hill", trail, remote().version, "other")
        val deletion = DriveHike.changed("hill", null, newer.version, "other")
        val file = files.records.keys.single()
        files.records.clear()
        files.records[file.copy(id = "newer")] = codec.encode(deletion)

        repeat(2) { upgraded.expectRetry() }
        assertThat(upgraded.read()).isNotNull()
        assertThat(remote()).isEqualTo(deletion)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun deletingTheRecoveredCopyAndThenRestoringItDeliberatelyAdvancesTheSeenDeletion() = runTest {
        val witness = recoveringOverDeletion()
        restoreAndSync(witness)
        witness.loseCheckpoints()
        witness.hikes.updateCustomName("hill", "Another edit")
        witness.sync()
        assertThat(remote().hike?.customName).isEqualTo("Another edit")
    }

    @Test
    fun aDeliberateRestoreCanRetryWhenItsUploadNeverLandedAndTheCheckpointWasLost() = runTest {
        val witness = recoveringOverDeletion()
        interruptRestore(witness)
        assertThat(remote().hike).isNull()
        witness.loseCheckpoints()
        repeat(2) { witness.sync() }
        assertThat(remote().hike).isEqualTo(witness.read())
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aRestoreAfterUpgradeMustRecheckTheWitnessedDeletionAfterDisconnection() = runTest {
        val witness = legacyWitness()
        interruptRestore(witness)
        verifyNewerDeletionSurvives(witness)
    }

    @Test
    fun aRestoreAfterUpgradeCanRetryWhenOnlyTheOriginalDeletionRemains() = runTest {
        val witness = legacyWitness()
        interruptRestore(witness)
        witness.loseCheckpoints()
        repeat(2) { witness.sync() }
        assertThat(remote().hike).isEqualTo(witness.read())
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aDeliberateRetryNeverAdvancesANewerDeletionEvenAfterUpgradeBackfill() = runTest {
        val witness = legacyWitness()
        witness.sync()
        interruptRestore(witness)
        verifyNewerDeletionSurvives(witness)
    }

    @Test
    fun aBackfilledDeletionReceiptCannotAuthorizeANewerDeletionBeforeFirstUpload() = runTest {
        val witness = legacyWitness()
        witness.sync()
        assertThat(importBackup(witness).restoredHikeCount).isEqualTo(1)
        verifyNewerDeletionSurvives(witness)
    }

    @Test
    fun aBackfilledReceiptMustStillMatchTheOnlyDeletionAfterCheckpointLoss() = runTest {
        val witness = legacyWitness()
        witness.sync()
        assertThat(importBackup(witness).restoredHikeCount).isEqualTo(1)
        witness.loseCheckpoints()
        verifyNewerDeletionSurvives(witness)
    }

    @Test
    fun aLocalAttemptCheckpointCannotAdvanceANewerDeletionBeforeDriveAcceptsTheRestore() = runTest {
        val witness = recoveringOverDeletion()
        interruptRestore(witness)
        verifyNewerDeletionSurvives(witness)
    }

    @Test
    fun anAttemptCheckpointStillNeedsTheDeletionThatAuthorizedTheRestore() = runTest {
        val witness = recoveringOverDeletion()
        interruptRestore(witness)
        val newer = DriveHike.changed("hill", trail, remote().version, "other")
        val deletion = DriveHike.changed("hill", null, newer.version, "other")
        files.records.clear()
        files.records[DriveFile("newer", "hill")] = codec.encode(deletion)
        repeat(2) { witness.expectRetry() }
        assertThat(remote()).isEqualTo(deletion)
        assertThat(witness.read()).isNotNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aConfirmedRestoreWithALostReplyStillAllowsAnEditWithTheCheckpointPresent() = runTest {
        retryInterruptedEdit(loseCheckpoints = false)
    }

    private suspend fun TestScope.retryInterruptedEdit(loseCheckpoints: Boolean) {
        val witness = recoveringOverDeletion()
        assertThat(importBackup(witness).restoredHikeCount).isEqualTo(1)
        files.afterCreate = { throw IOException("Lost reply") }
        witness.expectRetry()
        files.afterCreate = {}
        if (loseCheckpoints) witness.loseCheckpoints()
        witness.hikes.updateCustomName("hill", "Newer name")
        val restored = files.records.toMap()
        files.beforeCreate = { throw IOException("No connection") }
        witness.expectRetry()
        files.beforeCreate = {}
        assertThat(files.records).isEqualTo(restored)
        if (loseCheckpoints) witness.loseCheckpoints()
        witness.sync()
        assertThat(remote().hike?.customName).isEqualTo("Newer name")
        assertThat(remote().hike).isEqualTo(witness.read())
        files.reads.clear()
        witness.sync()
        assertThat(files.reads).isEmpty()
        assertThat(files.uploads).isEqualTo(4)
    }

    @Test
    fun retryingADeliberateRestoreCannotAdvanceANewerDeletion() = runTest {
        val witness = recoveringOverDeletion()
        interruptRestore(witness)
        witness.loseCheckpoints()
        verifyNewerDeletionSurvives(witness)
    }

    @Test
    fun aDeliberateRestoreCanRebaseAnEditAfterLosingItsUploadReplyAndCheckpoint() = runTest {
        retryInterruptedEdit(loseCheckpoints = true)
    }

    @Test
    fun aDeliberateRestoreCannotAdvanceANewerDeletionEvenWhenTheKnownOneRemains() = runTest {
        val witness = recoveringOverDeletion()
        assertThat(importBackup(witness).restoredHikeCount).isEqualTo(1)
        verifyNewerDeletionSurvives(witness)
    }

    @Test
    fun aDeliberateRestoreCannotUseADifferentAccountsDeletionReceipt() = runTest {
        val witness = recoveringOverDeletion()
        assertThat(importBackup(witness).restoredHikeCount).isEqualTo(1)
        val other = DriveConnection(files.account.copy(id = "other"), "other-writer")
        assertThat(runCatching { witness.sync(other) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(2)
        witness.sync()
        assertThat(remote().hike).isEqualTo(witness.read())
    }

    private suspend fun TestScope.interruptRestore(witness: Phone) {
        assertThat(importBackup(witness).restoredHikeCount).isEqualTo(1)
        files.beforeCreate = { throw IOException("No connection") }
        witness.expectRetry()
        files.beforeCreate = {}
    }

    private suspend fun verifyNewerDeletionSurvives(witness: Phone) {
        val newer = DriveHike.changed("hill", trail, remote().version, "other")
        val deletion = DriveHike.changed("hill", null, newer.version, "other")
        files.records[DriveFile("newer", "hill")] = codec.encode(deletion)
        val untouched = files.records.toMap()
        repeat(2) { witness.expectRetry() }
        assertThat(files.records).isEqualTo(untouched)
        assertThat(witness.read()).isNotNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    private suspend fun TestScope.recoveringOverDeletion(): Phone {
        val witness = legacyWitness()
        witness.sync()
        assertThat(importBackup(witness, recovering = true).restoredHikeCount).isEqualTo(1)
        witness.loseCheckpoints()
        witness.expectRetry()
        witness.hikes.deleteHikeById("hill")
        return witness
    }

    @Test
    fun aRecoveredCopyCannotUseAnEarlierDeletionAfterSyncingAnotherAccount() = runTest {
        val witness = legacyWitness()
        witness.sync()
        val deletion = files.records.toMap()
        val revisions = witness.db.portable.hikeRevisionDao()
        val receipt = checkNotNull(revisions.get("hill")?.appliedRevision)
        repeat(2) {
            if (it > 0) witness.hikes.deleteHikeById("hill")
            assertThat(importBackup(witness, recovering = true).restoredHikeCount).isEqualTo(1)
            witness.loseCheckpoints()
            witness.expectRetry()
        }
        files.records.clear()
        witness.sync(DriveConnection(files.account.copy(id = "other"), "other-writer"))
        files.records.clear()
        files.records.putAll(deletion)
        witness.expectRetry()
        val history = checkNotNull(revisions.get("hill")?.appliedRevision).lines()
        assertThat(history).hasSize(3)
        assertThat(history.last()).isEqualTo(receipt)
        assertThat(remote().hike).isNull()
        assertThat(witness.read()).isNotNull()
    }

    @Test
    fun aRecoveredCopyVerifiesTheLiveSuccessorEvenWhenItsDeletionIsStillListed() = runTest {
        val witness = legacyWitness()
        witness.sync()
        importBackup(witness, recovering = true)
        witness.loseCheckpoints()
        val newer = checkNotNull(witness.read()).copy(customName = "Later name")
        val successor = DriveHike.changed("hill", newer, remote().version, "other")
        files.records[DriveFile("newer", "hill")] = codec.encode(successor)

        witness.sync()
        assertThat(remote()).isEqualTo(successor)
        assertThat(witness.read()).isEqualTo(newer)
        assertThat(files.uploads).isEqualTo(2)

        witness.loseCheckpoints()
        witness.hikes.updateCustomName("hill", "Offline edit")
        witness.sync()
        assertThat(remote().hike?.customName).isEqualTo("Offline edit")
    }

    @Test
    fun aDeletingPhoneCannotRepublishAnUnmarkedCopyWhileItsDeletionIsMissing() = runTest {
        val checkpoint = deletingPhoneCheckpoint()
        assertThat(checkpoint.revision).isNotEmpty()
        assertThat(checkpoint.fileId).isEqualTo(files.records.keys.single().id)
        val restored = phone()
        restored.db.local.driveCheckpointDao().save(checkpoint)
        restored.seed()
        verifyRecoveryDefers(restored)
    }

    @Test
    fun anUnconfirmedDeletionMayHaveLandedBeforeThePortableLibraryWasRebuilt() = runTest {
        val checkpoint = deletingPhoneCheckpoint(loseReply = true)
        assertThat(checkpoint.fileId).isEmpty()
        val restored = phone()
        restored.db.local.driveCheckpointDao().save(checkpoint)
        restored.seed()
        verifyRecoveryDefers(restored)
    }

    @Test
    fun aDeletionReceiptBeforeRecoveryCanBlockButCannotAuthorizeAnUpload() = runTest {
        val witness = legacyWitness()
        witness.sync()
        assertThat(importBackup(witness, recovering = true).restoredHikeCount).isEqualTo(1)
        witness.loseCheckpoints()
        verifyRecoveryDefers(witness)
    }

    private suspend fun verifyRecoveryDefers(restored: Phone) {
        val local = checkNotNull(restored.read())
        val deletion = files.records.toMap()
        files.records.clear()

        repeat(2) { restored.expectRetry() }
        assertThat(files.records).isEmpty()
        files.records.putAll(deletion)
        repeat(2) { restored.expectRetry() }
        assertThat(files.records).isEqualTo(deletion)
        assertThat(restored.read()).isEqualTo(local)
        assertThat(files.uploads).isEqualTo(2)
    }

    private suspend fun TestScope.deletingPhoneCheckpoint(loseReply: Boolean = false): DriveCheckpointEntity {
        val original = phone()
        original.seed()
        original.sync()
        original.hikes.deleteHikeById("hill")
        if (loseReply) {
            files.afterCreate = { throw IOException("Lost reply") }
            original.expectRetry()
            files.afterCreate = {}
        } else {
            original.sync()
        }
        return original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
    }

    private suspend fun TestScope.legacyWitness(): Phone {
        val checkpoint = deletingPhoneCheckpoint()
        val upgraded = phone()
        upgraded.db.local.driveCheckpointDao().save(checkpoint.copy(revision = ""))
        return upgraded
    }

    private suspend fun TestScope.restoreAndSync(upgraded: Phone) {
        assertThat(importBackup(upgraded).restoredHikeCount).isEqualTo(1)
        upgraded.hikes.updateCustomName("hill", "Restored")
        repeat(2) { upgraded.sync() }
        assertThat(remote().hike?.customName).isEqualTo("Restored")
        assertThat(remote().hike).isEqualTo(upgraded.read())
        assertThat(files.uploads).isEqualTo(3)
    }

    private suspend fun TestScope.importBackup(
        upgraded: Phone,
        recovering: Boolean = false,
        archive: ArchivedHike = trail
    ): LibraryBackupOutcome.Restored {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val (dir, store) = createTestPhotoStore(dispatcher)
        try {
            val record = File(dir, "hill.json")
            record.outputStream().use { LibraryArchiveCodec.encodeHike(archive, it) }
            val importer = LibraryArchiveImporter(
                database = upgraded.db.portable,
                recovering = recovering,
                hikeDao = upgraded.hikes,
                trailPointDao = upgraded.places,
                hikeWalkDao = upgraded.walks,
                hikePhotoDao = upgraded.photos,
                localStateRepairer = HikeLocalStateRepairer(upgraded.hikes, upgraded.local, dispatcher, dispatcher),
                photoStore = store,
                defaultDispatcher = dispatcher
            )
            return importer.restore(
                listOf(StagedArchiveHike(record, emptyMap())),
                LibraryArchiveLimits(),
                EnglishHikeTitleWords
            ) { _, _ -> }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aPhoneThatSawOnlyADeletionCannotPublishAnArchivedCopyOverIt() = runTest {
        val (original, deleting) = paired()
        val backup = checkNotNull(original.read())
        deleting.hikes.deleteHikeById("hill")
        deleting.sync()

        val witness = phone()
        witness.sync()
        val checkpoint = witness.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        assertThat(checkpoint.revision).isEmpty()
        assertThat(witness.read()).isNull()

        // Only the device-local checkpoint survived. The restored portable database
        // has neither the original receipt nor a newer import marker.
        val restored = phone()
        restored.db.local.driveCheckpointDao().save(checkpoint)
        restored.seed(backup)

        repeat(2) { restored.expectRetry() }
        assertThat(restored.read()).isEqualTo(backup)
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aRestoreDuringAnotherHikesReadCannotAdvanceAnUnseenDeletion() = runTest {
        val witness = legacyWitness()
        witness.sync()
        val restored = DriveHike.changed("hill", trail, remote().version, "other")
        val deletion = DriveHike.changed("hill", null, restored.version, "other")
        val lake = trail.copy(id = "lake", places = emptyList(), walks = emptyList())
        files.records.clear()
        files.records[DriveFile("first", lake.id)] = codec.encode(DriveHike.changed(lake.id, lake, null, "other"))
        files.records[DriveFile("newer", "hill")] = codec.encode(deletion)
        val listing = files.records.toMap()
        files.afterRead = { file ->
            if (file.hikeId == lake.id) {
                assertThat(importBackup(witness).restoredHikeCount).isEqualTo(1)
            }
        }

        witness.expectRetry()
        files.afterRead = {}
        witness.expectRetry()
        assertThat(witness.hikes.getHikeById(lake.id)).isNotNull()
        assertThat(witness.read()).isNotNull()
        assertThat(files.records).isEqualTo(listing)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun restoringDuringANewerDeletionReadCannotAcquireThatDeletionAsItsBase() = runTest {
        val (original, other) = paired()
        original.hikes.deleteHikeById("hill")
        original.sync()
        other.sync()
        assertThat(importBackup(other).restoredHikeCount).isEqualTo(1)
        other.sync()
        other.hikes.deleteHikeById("hill")
        other.sync()
        val latest = remote()
        val uploads = files.uploads
        assertThat(latest.hike).isNull()
        files.afterRead = { assertThat(importBackup(original).restoredHikeCount).isEqualTo(1) }

        original.expectRetry()
        files.afterRead = {}
        repeat(2) { original.expectRetry() }
        assertThat(original.read()).isNotNull()
        assertThat(remote()).isEqualTo(latest)
        assertThat(files.uploads).isEqualTo(uploads)
    }

    @Test
    fun aLocalCopyThatAppearsDuringTheFirstDeletionReadCannotAcquireItsReceipt() = runTest {
        val original = phone()
        original.seed()
        original.sync()
        original.hikes.deleteHikeById("hill")
        original.sync()
        val late = phone()
        files.afterRead = { late.seed() }
        late.expectRetry()
        files.afterRead = {}
        late.expectRetry()
        assertThat(remote().hike).isNull()
        assertThat(late.read()).isNotNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun anUnmarkedCopyCouldHaveRemovedAPlaceOfflineBeforeTheUpgrade() = runTest {
        val original = phone()
        original.seed()
        original.sync()
        val restored = phone()
        val stale = original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        restored.db.local.driveCheckpointDao().save(stale)
        restored.seed()
        restored.places.deleteById("hill", "spring")
        original.walks.insert(walk("later"))
        original.sync()
        val cloud = remote()

        repeat(2) { restored.expectRetry() }
        assertThat(restored.places.getById("spring")).isNull()
        assertThat(remote()).isEqualTo(cloud)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun anEqualUnmarkedCopyCanReestablishAgreementAndMakeAnotherEdit() = runTest {
        val original = phone()
        original.seed()
        original.sync()
        val restored = phone()
        val stale = original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        restored.db.local.driveCheckpointDao().save(stale)
        restored.seed()
        restored.sync()
        assertThat(files.uploads).isEqualTo(1)

        restored.hikes.updateCustomName("hill", "After recovery")
        restored.sync()
        assertThat(remote().hike?.customName).isEqualTo("After recovery")
        assertThat(files.uploads).isEqualTo(2)
    }
}
