package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.model.DriveConnection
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
internal class RoomDriveFirstUploadTest : RoomDriveRestoreFixture() {
    @Test
    fun deletingALostFirstUploadRequiresADeletionThatSawIt() = runTest {
        val writer = lostFirstReply()
        val accepted = files.records.toMap()
        files.records.clear()
        val peer = phone()
        peer.seed()
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val sibling = remote()
        writer.hikes.deleteHikeById("hill")
        writer.loseCheckpoints()
        repeat(2) { writer.expectRetry() }
        assertThat(remote()).isEqualTo(sibling)
        files.records.putAll(accepted)
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isNull()
        assertThat(remote()).isEqualTo(deletion)
        assertThat(deletion.hike).isNull()
    }

    @Test
    fun aPeerRenameAloneConfirmsTheLostFirstReplyAfterCheckpointLoss() = runTest {
        val source = lostFirstReply()
        source.loseCheckpoints()
        val peer = phone()
        peer.sync()
        peer.hikes.updateCustomName("hill", "Summit")
        peer.sync()
        val latest = remote()
        assertThat(latest.hike?.customName).isEqualTo("Summit")
        repeat(2) { source.sync() }
        assertThat(source.read()).isEqualTo(latest.hike)
        assertThat(remote()).isEqualTo(latest)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aPeerDeletionAloneConfirmsTheFirstForkButWaitsForActiveWork() = runTest {
        val source = lostFirstReply(track = true)
        source.loseCheckpoints()
        val peer = phone()
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        assertThat(deletion.hike).isNull()
        source.active = true
        source.expectRetry()
        source.active = false
        assertThat(source.read()).isNotNull()
        repeat(2) { source.sync() }
        assertThat(source.read()).isNull()
        assertThat(remote()).isEqualTo(deletion)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aSuccessorCannotConfirmADifferentBackup() = runTest {
        val restored = recoverFrom(trail.copy(walks = emptyList()))
        val peer = phone()
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        repeat(2) { restored.expectRetry() }
        assertThat(restored.read()?.walks).isEmpty()
        assertThat(remote()).isEqualTo(deletion)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aDeletionNeedsTheRightAccountAndKeepsLocalPhotos() = runTest {
        val source = lostFirstReply()
        val writer = remote().version.clock.keys.single()
        source.loseCheckpoints()
        val peer = phone()
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        val other = DriveConnection(files.account.copy(id = "other"), writer)
        assertThat(runCatching { source.sync(other) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(source.read()).isNotNull()
        source.photos.insert(photo())
        repeat(2) { source.sync() }
        assertThat(source.photos.getById("picture")).isEqualTo(photo())
        assertThat(source.read()).isNotNull()
        assertThat(remote()).isEqualTo(deletion)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aReceiptAloneReplaysTheExactWriteRetiredByAPeerDeletion() = runTest {
        val source = lostFirstReply()
        source.loseCheckpoints()
        verifyReplay(source) { hikes.deleteHikeById("hill") }
    }

    @Test
    fun aReceiptAloneCanReplayTheFirstForkOfAnAlreadyTrackedHike() = runTest {
        val source = lostFirstReply(track = true)
        source.loseCheckpoints()
        verifyReplay(source) { places.deleteById("hill", "spring") }
    }

    @Test
    fun aRecoveredCopyReusesTheCheckpointWriterSoARemovedPlaceStaysGone() = runTest {
        val restored = recoverFrom(trail)
        verifyReplay(restored) { places.deleteById("hill", "spring") }
    }

    @Test
    fun aDifferentBackupCannotReuseTheCheckpointTick() = runTest {
        val restored = recoverFrom(trail.copy(walks = emptyList()))
        files.records.clear()
        repeat(2) { restored.expectRetry() }
        assertThat(files.records).isEmpty()
        assertThat(restored.read()?.walks).isEmpty()
    }

    @Test
    fun aReceiptCannotReplayAnUnknownWriterOrChangedContent() = runTest {
        val source = lostFirstReply()
        source.loseCheckpoints()
        files.records.clear()
        val failure = runCatching { source.sync(DriveConnection(files.account, "reconnected")) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        source.hikes.updateCustomName("hill", "Offline")
        source.expectRetry()
        assertThat(files.records).isEmpty()
        assertThat(source.read()?.customName).isEqualTo("Offline")
    }

    private suspend fun TestScope.lostFirstReply(track: Boolean = false): Phone {
        val source = phone()
        source.seed()
        if (track) source.read()
        files.afterCreate = { throw IOException("Lost reply") }
        source.expectRetry()
        files.afterCreate = {}
        return source
    }

    private suspend fun TestScope.recoverFrom(archive: ArchivedHike): Phone {
        val source = lostFirstReply()
        val restored = phone()
        val attempt = source.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        restored.db.local.driveCheckpointDao().save(attempt)
        importBackup(restored, recovering = true, archive = archive)
        return restored
    }

    private suspend fun TestScope.verifyReplay(retrying: Phone, change: suspend Phone.() -> Unit) {
        val first = remote()
        val peer = phone()
        peer.sync()
        peer.change()
        peer.sync()
        val latest = remote()
        val hidden = files.records.toMap()
        repeat(2) {
            files.records.clear()
            retrying.sync()
            assertThat(remote()).isEqualTo(first)
        }
        files.records.putAll(hidden)
        repeat(2) { retrying.sync() }
        assertThat(remote()).isEqualTo(latest)
        assertThat(retrying.read()).isEqualTo(latest.hike)
    }
}
