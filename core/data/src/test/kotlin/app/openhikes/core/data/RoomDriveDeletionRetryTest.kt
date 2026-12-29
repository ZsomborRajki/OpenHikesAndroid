package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveFile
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
internal class RoomDriveDeletionRetryTest : RoomDriveRestoreFixture() {
    @Test
    fun anEmptyListingCannotSettleAnUnconfirmedDeletion() = runTest {
        val (writer, peer) = paired()
        deleteAndLoseReply(writer, peer)
        val accepted = files.records.toMap()
        files.records.clear()
        repeat(2) { writer.expectRetry() }
        files.records.putAll(accepted)
        repeat(2) { writer.sync() }
        assertThat(files.uploads).isEqualTo(2)
        assertThat(writer.read()).isNull()
    }

    @Test
    fun aFailedCheckpointOnTheOriginalKeepsTheDeletionThePeerRestored() = runTest {
        val (writer, peer) = paired()
        verifyRetry(writer, peer, files.records.toMap()) {
            writer.failCheckpoint(expected = null)
        }
    }

    @Test
    fun anOfflineRetryAfterAnInterruptedPlaceEditKeepsTheDeletionThePeerRestored() = runTest {
        val (writer, peer) = paired()
        val original = files.records.toMap()
        writer.places.insert(checkNotNull(writer.places.getById("spring")).copy(id = "shelter"))
        loseReply(writer)
        peer.sync()
        verifyRetry(writer, peer, original) {
            var attempted = false
            files.beforeCreate = {
                attempted = true
                throw IOException("Offline")
            }
            writer.expectRetry()
            files.beforeCreate = {}
            assertThat(attempted).isTrue()
        }
    }

    @Test
    fun anOlderDeletionCannotSettleTheDeletionOfAnInterruptedRestore() = runTest {
        val (writer, peer) = paired()
        writer.hikes.deleteHikeById("hill")
        writer.sync()
        peer.sync()
        val older = files.records.toMap()
        assertThat(importBackup(writer).restoredHikeCount).isEqualTo(1)
        loseReply(writer)
        peer.sync()
        verifyRetry(writer, peer, older) {
            repeat(2) { writer.expectRetry() }
        }
    }

    @Test
    fun aDeletionThatNeverReachedDriveRetriesWithItsOriginalClockAfterCheckpointLoss() = runTest {
        val (writer, peer) = paired()
        writer.hikes.deleteHikeById("hill")
        files.beforeCreate = { throw IOException("Offline") }
        writer.expectRetry()
        files.beforeCreate = {}
        val proposal = writer.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        assertThat(files.uploads).isEqualTo(1)
        writer.loseCheckpoints()
        repeat(2) { writer.sync() }
        peer.sync()
        assertThat(remote().version.checkpoint()).isEqualTo(proposal.versionJson)
        assertThat(peer.read()).isNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun retryingFromTheOriginalSendsTheIdenticalDeletion() = runTest {
        val (writer, peer) = paired()
        val original = files.records.toMap()
        deleteAndLoseReply(writer, peer)
        val deletion = remote()
        files.records.clear()
        files.records.putAll(original)
        writer.sync()
        assertThat(remote()).isEqualTo(deletion)
    }

    private suspend fun TestScope.verifyRetry(
        writer: Phone,
        peer: Phone,
        stale: Map<DriveFile, ByteArray>,
        retry: suspend () -> Unit
    ) {
        deleteAndLoseReply(writer, peer)
        assertThat(importBackup(peer).restoredHikeCount).isEqualTo(1)
        peer.hikes.updateCustomName("hill", "Afternoon")
        peer.sync()
        val restored = files.records.toMap()
        val uploads = files.uploads
        files.records.clear()
        files.records.putAll(stale)
        retry()
        assertThat(writer.read()).isNull()
        assertThat(files.records).isEqualTo(stale)
        writer.loseCheckpoints()
        files.records.clear()
        files.records.putAll(restored)
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isEqualTo(peer.read())
        assertThat(files.records).isEqualTo(restored)
        assertThat(files.uploads).isEqualTo(uploads)
    }

    private suspend fun deleteAndLoseReply(writer: Phone, peer: Phone) {
        writer.hikes.deleteHikeById("hill")
        loseReply(writer)
        peer.sync()
        assertThat(remote().hike).isNull()
        writer.loseCheckpoints()
    }

    private suspend fun loseReply(writer: Phone) {
        files.afterCreate = { throw IOException("Lost reply") }
        writer.expectRetry()
        files.afterCreate = {}
    }
}
