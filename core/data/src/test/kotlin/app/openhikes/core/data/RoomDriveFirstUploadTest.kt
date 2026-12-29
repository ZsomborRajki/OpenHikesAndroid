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
