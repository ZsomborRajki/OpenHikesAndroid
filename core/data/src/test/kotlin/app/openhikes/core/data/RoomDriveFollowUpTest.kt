package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveHike
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveFollowUpTest : RoomDriveRestoreFixture() {
    @Test
    fun deletingALostRestoreAcceptsTheDeletionThatSawItAfterCheckpointLoss() = runTest {
        val (writer, peer) = interrupted()
        writer.hikes.deleteHikeById("hill")
        writer.loseCheckpoints()
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isNull()
        assertThat(deletion.hike).isNull()
        assertThat(remote()).isEqualTo(deletion)
    }

    @Test
    fun aRenameOverTheStaleDeletionKeepsTheRestoredPlaceRemoved() = runTest {
        verifyRename(restore = true, stale = true)
    }

    @Test
    fun aRenameCanMergeDirectlyWithTheSuccessorThatRemovedThePlace() = runTest {
        verifyRename(restore = true, stale = false)
    }

    @Test
    fun aRenameThatFailedOverTheOldDeletionCanRetryAgainstTheRestoresSuccessor() = runTest {
        verifyFailedFollowUp(stale = true)
    }

    @Test
    fun aWalkThatFailedOverTheRestoresSuccessorCanRetryAgainstThatSameSuccessor() = runTest {
        verifyFailedFollowUp(stale = false)
    }

    private suspend fun TestScope.verifyFailedFollowUp(stale: Boolean) {
        val (first, second, parent) = interrupted()
        second.sync()
        second.places.deleteById("hill", "spring")
        second.sync()
        val successor = files.records.toMap()
        if (stale) {
            first.hikes.updateCustomName("hill", "Morning")
            files.records.clear()
            files.records.putAll(parent)
        } else {
            first.walks.insert(walk("second"))
        }
        val expected = checkNotNull(first.read()).copy(places = emptyList())
        var attempts = 0
        files.beforeCreate = {
            attempts++
            throw IOException("Offline")
        }
        repeat(2) { first.expectRetry() }
        files.beforeCreate = {}
        assertThat(attempts).isEqualTo(2)
        files.records.clear()
        files.records.putAll(parent)
        val unrelated = DriveHike.changed("hill", trail, remote().version, "other")
        val deletion = DriveHike.changed("hill", null, unrelated.version, "other")
        files.records[DriveFile("newer", "hill")] = codec.encode(deletion)
        repeat(2) { first.expectRetry() }
        files.records.clear()
        files.records.putAll(successor)
        repeat(2) { first.sync() }
        second.sync()
        assertThat(remote().hike).isEqualTo(expected)
        assertThat(first.read()).isEqualTo(expected)
        assertThat(second.read()).isEqualTo(expected)
    }

    @Test
    fun aRenameAfterAPendingPlaceEditKeepsThePlaceRemovedAfterCheckpointLoss() = runTest {
        verifyRename(restore = false, stale = true)
    }

    @Test
    fun aRenamePreservesTheAttemptedPlaceWhenDriveAlsoListsItsParent() = runTest {
        verifyRename(restore = false, stale = true, includeAttempt = true)
    }

    @Test
    fun deletingAnUnconfirmedPlaceEditRetiresItWhenOnlyItsParentIsListed() = runTest {
        val (first, second, parent) = interrupted(restore = false)
        second.sync()
        val live = files.records.toMap()
        val attempt = remote()
        first.hikes.deleteHikeById("hill")
        first.loseCheckpoints()
        files.records.clear()
        repeat(2) { first.expectRetry() }
        files.records.putAll(parent)
        first.sync()
        assertThat(remote().version.covers(attempt.version)).isTrue()
        files.records.putAll(live)
        first.sync()
        second.sync()
        assertThat(remote().hike).isNull()
        assertThat(first.read()).isNull()
        assertThat(second.read()).isNull()
    }

    @Test
    fun aDifferentRestoreCannotGuessWhichPlacesTheAttemptWroteAfterCheckpointLoss() = runTest {
        val (first, _, parent) = interrupted()
        val complete = files.records.toMap()
        first.hikes.updateCustomName("hill", "Morning")
        first.loseCheckpoints()
        files.records.clear()
        repeat(2) { first.expectRetry() }
        files.records.putAll(parent)
        repeat(2) { first.expectRetry() }
        assertThat(files.records).isEqualTo(parent)
        assertThat(first.read()?.customName).isEqualTo("Morning")
        files.records.putAll(complete)
        first.sync()
        assertThat(remote().hike?.customName).isEqualTo("Morning")
    }

    @Test
    fun deletingTheRestoreRetiresItEvenWhenOnlyItsParentIsListed() = runTest {
        verifyDelete(loseCheckpoint = false)
    }

    @Test
    fun deletingTheRestoreWaitsForProofAfterCheckpointLoss() = runTest {
        verifyDelete(loseCheckpoint = true)
    }

    @Test
    fun aPeerRestoreCanSettleTheLostReplyToDeletingAPendingRestore() = runTest {
        val (first, second) = interruptedDeletion()
        verifyDeletionSuccessor(first, second, deleteAgain = false)
    }

    @Test
    fun aPeerDeletionCanSettleTheLostReplyToDeletingAPendingRestore() = runTest {
        val (first, second) = interruptedDeletion()
        verifyDeletionSuccessor(first, second, deleteAgain = true)
    }

    @Test
    fun unrelatedHeadsCannotSettleTheDeletionOfAPendingRestore() = runTest {
        val (first, _, parent) = interruptedDeletion()
        val accepted = files.records.toMap()
        val other = DriveHike.changed("hill", trail, codec.decode("hill", parent.values.single()).version, "other")
        val removed = DriveHike.changed("hill", null, other.version, "other")
        for (record in listOf(other, removed)) {
            files.records.clear()
            files.records[DriveFile("other", "hill")] = codec.encode(record)
            first.expectRetry()
            assertThat(first.read()).isNull()
            assertThat(remote()).isEqualTo(record)
        }
        files.records.clear()
        files.records.putAll(accepted)
        val uploads = files.uploads
        first.sync()
        assertThat(files.uploads).isEqualTo(uploads)
        assertThat(first.read()).isNull()
    }

    @Test
    fun aPeerRestoreSettlesDeletionOfAPendingRestoreAfterCheckpointLoss() = runTest {
        val (first, second) = interruptedDeletion()
        first.loseCheckpoints()
        verifyDeletionSuccessor(first, second, deleteAgain = false)
    }

    @Test
    fun aPeerRestoreSettlesDeletionOfAPendingEditAfterCheckpointLoss() = runTest {
        val (first, second) = interruptedDeletion(restore = false)
        first.loseCheckpoints()
        verifyDeletionSuccessor(first, second, deleteAgain = false)
    }

    @Test
    fun aPeerRestoreSettlesDeletionOfAnAgreedHikeAfterCheckpointLoss() = runTest {
        val (first, second) = paired()
        loseDeletionReply(first, second)
        first.loseCheckpoints()
        verifyDeletionSuccessor(first, second, deleteAgain = false)
    }

    @Test
    fun onlyTheExactDeletionCanSettleAnUnrelatedRestoreAfterCheckpointLoss() = runTest {
        val (first, second, parent) = interruptedDeletion()
        first.loseCheckpoints()
        val accepted = files.records.toMap()
        val deletion = remote()
        files.records.clear()
        files.records.putAll(parent)
        first.expectRetry()
        val other = DriveHike.changed("hill", trail.copy(rawRoutePointCount = 0), remote().version, "other")
        files.records[DriveFile("other", "hill")] = codec.encode(other)
        val stale = files.records.toMap()
        repeat(2) { first.expectRetry() }
        assertThat(first.read()).isNull()
        assertThat(files.records).isEqualTo(stale)

        files.records.putAll(accepted)
        repeat(2) { first.sync() }
        second.sync()
        assertThat(remote()).isEqualTo(DriveHike.merge(listOf(deletion, other)))
        assertThat(first.read()).isEqualTo(other.hike)
        assertThat(second.read()).isEqualTo(other.hike)
    }

    private suspend fun TestScope.interruptedDeletion(
        restore: Boolean = true
    ): Triple<Phone, Phone, Map<DriveFile, ByteArray>> {
        val (first, second, parent) = interrupted(restore)
        files.records.clear()
        files.records.putAll(parent)
        loseDeletionReply(first, second)
        return Triple(first, second, parent)
    }

    private suspend fun loseDeletionReply(first: Phone, second: Phone) {
        first.hikes.deleteHikeById("hill")
        files.afterCreate = { throw IOException("Lost deletion reply") }
        first.expectRetry()
        files.afterCreate = {}
        second.sync()
        assertThat(remote().hike).isNull()
    }

    private suspend fun TestScope.verifyDeletionSuccessor(first: Phone, second: Phone, deleteAgain: Boolean) {
        val deletion = remote()
        assertThat(importBackup(second).restoredHikeCount).isEqualTo(1)
        second.hikes.updateCustomName("hill", "Afternoon")
        second.sync()
        if (deleteAgain) {
            second.hikes.deleteHikeById("hill")
            second.sync()
        }
        val successor = remote()
        assertThat(successor.version.clock).isNotEqualTo(deletion.version.clock)
        assertThat(successor.version.covers(deletion.version)).isTrue()
        val uploads = files.uploads
        repeat(2) { first.sync() }
        second.sync()
        assertThat(first.read()).isEqualTo(successor.hike)
        assertThat(second.read()).isEqualTo(successor.hike)
        assertThat(remote()).isEqualTo(successor)
        assertThat(files.uploads).isEqualTo(uploads)
    }

    @Test
    fun replacingAnUnacknowledgedPlaceWithADifferentOneDoesNotBringItBack() = runTest {
        verifyPlaceRemoval(addAnother = true)
    }

    @Test
    fun removingAnUnacknowledgedPlaceCanReturnToTheOriginalContent() = runTest {
        verifyPlaceRemoval(addAnother = false)
    }

    @Test
    fun editingAnotherNoteCannotReviveARemovedPlaceOrAnUndoneRename() = runTest {
        verifyPlaceRemoval(addAnother = false, editNote = true)
    }

    private suspend fun TestScope.verifyPlaceRemoval(addAnother: Boolean, editNote: Boolean = false) {
        val (first, second) = paired()
        val spring = checkNotNull(first.places.getById("spring"))
        first.places.insert(spring.copy(id = "shelter", name = "Shelter"))
        if (editNote) {
            first.places.updateDetails("spring", "Spring", null, "Morning")
            first.hikes.updateCustomName("hill", "Morning")
        }
        files.afterCreate = { throw IOException("Lost place reply") }
        first.expectRetry()
        files.afterCreate = {}
        first.places.deleteById("hill", "shelter")
        if (addAnother) first.places.insert(spring.copy(id = "pond", name = "Pond"))
        if (editNote) {
            first.places.updateDetails("spring", "Spring", null, "Evening")
            first.hikes.updateCustomName("hill", null)
        }
        val expected = checkNotNull(first.read())
        first.loseCheckpoints()
        repeat(2) { first.sync() }
        second.sync()
        assertThat(remote().hike).isEqualTo(expected)
        assertThat(first.read()).isEqualTo(expected)
        assertThat(second.read()).isEqualTo(expected)
    }

    private suspend fun TestScope.verifyDelete(loseCheckpoint: Boolean) {
        val (first, second, parent) = interrupted()
        second.sync()
        val live = files.records.toMap()
        val attempt = remote()
        first.hikes.deleteHikeById("hill")
        if (loseCheckpoint) first.loseCheckpoints()
        files.records.clear()
        repeat(2) { first.expectRetry() }
        files.records.putAll(parent)
        if (loseCheckpoint) {
            repeat(2) { first.expectRetry() }
            assertThat(files.records).isEqualTo(parent)
        } else {
            files.beforeCreate = { throw IOException("Offline") }
            first.expectRetry()
            files.beforeCreate = {}
            repeat(2) { first.sync() }
            assertThat(remote().version.covers(attempt.version)).isTrue()
        }
        files.records.putAll(live)
        first.sync()
        second.sync()
        assertThat(remote().hike).isNull()
        assertThat(first.read()).isNull()
        assertThat(second.read()).isNull()
    }

    private suspend fun TestScope.verifyRename(restore: Boolean, stale: Boolean, includeAttempt: Boolean = false) {
        val (first, second, parent) = interrupted(restore)
        val listing = if (includeAttempt) files.records.toMap() else parent
        second.sync()
        val attempt = remote()
        second.places.deleteById("hill", "spring")
        second.sync()
        first.hikes.updateCustomName("hill", "Morning")
        if (!restore) first.loseCheckpoints()
        if (stale) {
            val hidden = files.records.toMap()
            files.records.clear()
            repeat(2) { first.expectRetry() }
            files.records.putAll(listing)
            files.beforeCreate = { throw IOException("Offline") }
            repeat(2) { first.expectRetry() }
            files.beforeCreate = {}
            first.sync()
            assertThat(remote().version.places).isEqualTo(attempt.version.places)
            files.records.putAll(hidden)
        }
        first.sync()
        second.sync()
        assertThat(remote().hike?.customName).isEqualTo("Morning")
        assertThat(remote().hike?.places).isEmpty()
        assertThat(first.read()).isEqualTo(remote().hike)
        assertThat(second.read()).isEqualTo(first.read())
    }

    private suspend fun TestScope.interrupted(
        restore: Boolean = true
    ): Triple<Phone, Phone, Map<DriveFile, ByteArray>> {
        val (first, second) = paired()
        if (restore) {
            first.hikes.deleteHikeById("hill")
            first.sync()
            second.sync()
            assertThat(importBackup(first).restoredHikeCount).isEqualTo(1)
        } else {
            first.places.updateDetails("spring", "Spring", null, "Water here")
        }
        val parent = files.records.toMap()
        files.afterCreate = { throw IOException("Reply lost") }
        first.expectRetry()
        files.afterCreate = {}
        return Triple(first, second, parent)
    }
}
