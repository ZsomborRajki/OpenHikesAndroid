package app.openhikes.core.data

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
internal class RoomDrivePendingRetirementTest : RoomDriveRestoreFixture() {
    @Test
    fun aPeerCanIndependentlyRetireTheRenameAfterOurDeletionFailed() = runTest {
        val (writer, peer) = paired()
        writer.hikes.updateCustomName("hill", "Morning")
        loseReply(writer)
        verifyRetirement(writer, peer)
    }

    @Test
    fun aPeerCanRestoreAfterIndependentlyRetiringAnAcknowledgedEdit() = runTest {
        val (writer, peer) = paired()
        writer.hikes.updateCustomName("hill", "Morning")
        writer.sync()
        verifyRetirement(writer, peer, restore = true)
    }

    @Test
    fun aPeerCanIndependentlyRetireAnInterruptedFirstUpload() = runTest {
        val writer = phone()
        writer.seed()
        loseReply(writer)
        verifyRetirement(writer, phone())
    }

    @Test
    fun aPeerCanRestoreAfterIndependentlyRetiringAnInterruptedRestore() = runTest {
        val (writer, peer) = paired()
        writer.hikes.deleteHikeById("hill")
        writer.sync()
        peer.sync()
        assertThat(importBackup(writer).restoredHikeCount).isEqualTo(1)
        loseReply(writer)
        verifyRetirement(writer, peer, restore = true)
    }

    private suspend fun TestScope.verifyRetirement(writer: Phone, peer: Phone, restore: Boolean = false) {
        peer.sync()
        assertThat(peer.read()).isEqualTo(checkNotNull(writer.read()))
        writer.hikes.deleteHikeById("hill")
        var attempted = false
        files.beforeCreate = {
            attempted = true
            throw IOException("Offline")
        }
        writer.expectRetry()
        files.beforeCreate = {}
        assertThat(attempted).isTrue()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        assertThat(remote().hike).isNull()
        if (restore) {
            assertThat(importBackup(peer).restoredHikeCount).isEqualTo(1)
            peer.hikes.updateCustomName("hill", "Afternoon")
            peer.sync()
        }
        writer.loseCheckpoints()
        val latest = remote()
        val uploads = files.uploads
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isEqualTo(latest.hike)
        assertThat(remote()).isEqualTo(latest)
        assertThat(files.uploads).isEqualTo(uploads)
    }

    @Test
    fun aPeerCanRetireAnUnchangedRenameAfterBothUploadRepliesWereLost() = runTest {
        val writer = phone()
        writer.seed()
        loseReply(writer)
        writer.hikes.updateCustomName("hill", "Morning")
        loseReply(writer)
        verifyUnchanged(writer, phone())
    }

    @Test
    fun aPeerCanRetireAnUnchangedRestoreAfterItsReplyWasLost() = runTest {
        val (writer, peer) = paired()
        writer.hikes.deleteHikeById("hill")
        writer.sync()
        peer.sync()
        assertThat(importBackup(writer).restoredHikeCount).isEqualTo(1)
        loseReply(writer)
        verifyUnchanged(writer, peer)
    }

    private suspend fun verifyUnchanged(writer: Phone, peer: Phone) {
        peer.sync()
        assertThat(peer.read()).isEqualTo(checkNotNull(writer.read()))
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        val uploads = files.uploads
        writer.loseCheckpoints()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isNull()
        assertThat(remote()).isEqualTo(deletion)
        assertThat(files.uploads).isEqualTo(uploads)
    }

    @Test
    fun aPeerCanAddAWalkToTheUnchangedRenameAfterItsReplyWasLost() = runTest {
        val (writer, peer) = paired()
        writer.hikes.updateCustomName("hill", "Morning")
        loseReply(writer)
        peer.sync()
        peer.walks.insert(walk("later"))
        peer.sync()
        val latest = remote()
        writer.loseCheckpoints()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isEqualTo(latest.hike)
        assertThat(remote()).isEqualTo(latest)
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aMatchingReimportIsANewRevisionEvenIfAPeerRetiredTheSameContent() = runTest {
        val (writer, peer) = paired()
        writer.hikes.updateCustomName("hill", "Morning")
        loseReply(writer)
        verifyReimport(writer, peer)
    }

    @Test
    fun aMatchingReimportIsANewRevisionAfterALostFirstReply() = runTest {
        val writer = phone()
        writer.seed()
        loseReply(writer)
        verifyReimport(writer, phone())
    }

    private suspend fun TestScope.verifyReimport(writer: Phone, peer: Phone) {
        val sent = checkNotNull(writer.read())
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        writer.hikes.deleteHikeById("hill")
        assertThat(importBackup(writer, archive = sent).restoredHikeCount).isEqualTo(1)
        writer.loseCheckpoints()
        repeat(2) { writer.expectRetry() }
        assertThat(writer.read()).isEqualTo(sent)
        assertThat(remote()).isEqualTo(deletion)
    }

    @Test
    fun aPeerRetiringTheAttemptCannotDiscardALaterWalk() = runTest {
        val (writer, peer) = paired()
        writer.hikes.updateCustomName("hill", "Morning")
        loseReply(writer)
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        writer.walks.insert(walk("later"))
        writer.loseCheckpoints()
        repeat(2) { writer.expectRetry() }
        assertThat(writer.read()?.walks?.map { it.id }).containsExactly("outing", "later")
        assertThat(remote()).isEqualTo(deletion)
    }

    @Test
    fun aFailedJoinedProposalCanSettleOnThePeersDeletionAlone() = runTest {
        val (writer, peer) = paired()
        writer.hikes.deleteHikeById("hill")
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        files.beforeCreate = { throw IOException("Offline") }
        writer.expectRetry()
        files.beforeCreate = {}
        writer.loseCheckpoints()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isNull()
        assertThat(remote()).isEqualTo(deletion)
    }

    @Test
    fun aPeerDeletingDuringTheSecondUploadCannotReviveItAfterBothRepliesWereLost() = runTest {
        val writer = phone()
        val peer = phone()
        writer.seed()
        loseReply(writer)
        writer.hikes.updateCustomName("hill", "Morning")
        files.beforeCreate = {
            files.beforeCreate = {}
            peer.sync()
            peer.hikes.deleteHikeById("hill")
            peer.sync()
            files.afterCreate = { throw IOException("Lost reply") }
        }
        writer.expectRetry()
        files.afterCreate = {}
        assertThat(files.records).hasSize(2)
        writer.hikes.deleteHikeById("hill")
        writer.loseCheckpoints()
        repeat(2) { writer.sync() }
        peer.sync()
        assertThat(writer.read()).isNull()
        assertThat(peer.read()).isNull()
        assertThat(remote().hike).isNull()
    }

    @Test
    fun anIndependentRetirementCannotAuthorizeAReimport() = runTest {
        val (writer, peer) = paired()
        writer.hikes.updateCustomName("hill", "Morning")
        loseReply(writer)
        peer.sync()
        writer.hikes.deleteHikeById("hill")
        files.beforeCreate = { throw IOException("Offline") }
        writer.expectRetry()
        files.beforeCreate = {}
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        writer.loseCheckpoints()
        assertThat(importBackup(writer).restoredHikeCount).isEqualTo(1)
        repeat(2) { writer.expectRetry() }
        assertThat(writer.read()).isNotNull()
        assertThat(remote()).isEqualTo(deletion)
    }

    @Test
    fun deletingTheFirstUploadDoesNotRetireTheHiddenSecondUpload() = runTest {
        verifyHiddenRename(loseFirstCheckpoint = false)
    }

    @Test
    fun recoveringTheFirstUploadBeforeRenamingStillProtectsTheHiddenSecondUpload() = runTest {
        verifyHiddenRename(loseFirstCheckpoint = true)
    }

    private suspend fun TestScope.verifyHiddenRename(loseFirstCheckpoint: Boolean) {
        val writer = phone()
        writer.seed()
        loseReply(writer)
        if (loseFirstCheckpoint) writer.loseCheckpoints()
        writer.hikes.updateCustomName("hill", "Morning")
        loseReply(writer)
        val rename = files.records.entries.last().toPair()
        val hidden = codec.decode("hill", rename.second)
        assertThat(hidden.hike?.customName).isEqualTo("Morning")
        files.records.remove(rename.first)
        writer.hikes.deleteHikeById("hill")
        writer.loseCheckpoints()
        val peer = phone()
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val sibling = remote()
        repeat(2) { writer.expectRetry() }
        assertThat(remote()).isEqualTo(sibling)
        files.records += rename
        repeat(2) { writer.sync() }
        peer.sync()
        assertThat(writer.read()).isNull()
        assertThat(peer.read()).isNull()
        assertThat(remote().hike).isNull()
        assertThat(remote().version.covers(hidden.version)).isTrue()
    }

    private suspend fun loseReply(writer: Phone) {
        val uploads = files.uploads
        files.afterCreate = { throw IOException("Lost reply") }
        writer.expectRetry()
        files.afterCreate = {}
        assertThat(files.uploads).isEqualTo(uploads + 1)
    }
}
