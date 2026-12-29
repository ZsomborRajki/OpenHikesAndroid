package app.openhikes.core.data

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
internal class RoomDriveReplayTest : RoomDriveRestoreFixture() {
    @Test
    fun aStaleOriginalCannotTurnALostRenameIntoANewWrite() = runTest {
        replay(restore = false, loseCheckpoint = true)
    }

    @Test
    fun aStaleDeletionCannotTurnALostRestoreIntoANewWrite() = runTest {
        replay(restore = true, loseCheckpoint = false)
    }

    @Test
    fun aStaleDeletionCannotTurnALostRestoreIntoANewWriteAfterCheckpointLoss() = runTest {
        replay(restore = true, loseCheckpoint = true)
    }

    @Test
    fun retryingARecoveryAfterAnotherCheckpointLossKeepsTheSameWriter() = runTest {
        replay(restore = false, loseCheckpoint = true, recoverBeforeSend = true)
    }

    @Test
    fun aReconnectedRestoreUsesTheCheckpointWriterSoAPeerCanRemoveAPlace() = runTest {
        replay(restore = true, loseCheckpoint = false, removePlace = true, reconnect = true)
    }

    @Test
    fun aPeerDeletionThatSawTheRestoreCanSettleItsLostReply() = runTest {
        replay(restore = true, loseCheckpoint = false, stale = false)
    }

    @Test
    fun aPeerPlaceRemovalThatSawTheRestoreCanSettleItsLostReply() = runTest {
        replay(restore = true, loseCheckpoint = false, stale = false, removePlace = true)
    }

    private suspend fun TestScope.replay(
        restore: Boolean,
        loseCheckpoint: Boolean,
        recoverBeforeSend: Boolean = false,
        removePlace: Boolean = false,
        reconnect: Boolean = false,
        stale: Boolean = true
    ) {
        val (first, second) = paired()
        if (restore) {
            first.hikes.deleteHikeById("hill")
            first.sync()
            second.sync()
            assertThat(importBackup(first).restoredHikeCount).isEqualTo(1)
        } else {
            first.hikes.updateCustomName("hill", "Morning")
        }
        val ancestor = files.records.toMap()
        if (recoverBeforeSend) first.loseCheckpoints()
        files.afterCreate = { throw IOException("Reply lost") }
        first.expectRetry()
        files.afterCreate = {}
        second.sync()
        val attempt = remote()
        assertThat(attempt.hike).isEqualTo(checkNotNull(first.read()))
        if (removePlace) second.places.deleteById("hill", "spring") else second.hikes.deleteHikeById("hill")
        second.sync()
        val successor = remote()
        val hidden = files.records.toMap()

        if (loseCheckpoint) first.loseCheckpoints()
        if (stale) {
            files.records.clear()
            files.records.putAll(ancestor)
            if (reconnect) first.sync(DriveConnection(files.account, "reconnected")) else first.sync()
            assertThat(remote()).isEqualTo(attempt)
            files.records.putAll(hidden)
        }
        val uploads = files.uploads
        first.sync()
        second.sync()
        assertThat(files.uploads).isEqualTo(uploads)
        assertThat(first.read()).isEqualTo(successor.hike)
        assertThat(second.read()).isEqualTo(successor.hike)
        assertThat(remote()).isEqualTo(successor)
    }

    @Test
    fun aMissingParentOrUnknownWriterCannotAuthorizeANewCopyOfTheSameEdit() = runTest {
        val (first, second) = paired()
        val parent = files.records.toMap()
        first.hikes.updateCustomName("hill", "Morning")
        files.beforeCreate = { throw IOException("Offline") }
        first.expectRetry()
        files.beforeCreate = {}
        first.loseCheckpoints()
        files.records.clear()
        first.expectRetry()
        assertThat(files.records).isEmpty()
        files.records.putAll(parent)
        val failure = runCatching { first.sync(DriveConnection(files.account, "reconnected")) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(files.records).isEqualTo(parent)
        assertThat(first.read()?.customName).isEqualTo("Morning")
        first.sync()
        second.sync()
        assertThat(second.read()?.customName).isEqualTo("Morning")
    }

    @Test
    fun aLaterEditStillUploadsWhenThePreviousSendFailedBeforeCreation() = runTest {
        val (first, second) = paired()
        first.hikes.updateCustomName("hill", "Morning")
        files.beforeCreate = { throw IOException("Offline") }
        first.expectRetry()
        files.beforeCreate = {}
        first.loseCheckpoints()
        first.places.deleteById("hill", "spring")
        first.sync()
        second.sync()
        assertThat(second.read()?.customName).isEqualTo("Morning")
        assertThat(second.read()?.places).isEmpty()
        assertThat(remote().hike).isEqualTo(first.read())
    }
}
