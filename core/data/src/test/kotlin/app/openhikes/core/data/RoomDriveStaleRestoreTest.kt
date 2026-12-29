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
internal class RoomDriveStaleRestoreTest : RoomDriveRestoreFixture() {
    @Test
    fun theOriginalFileCannotConfirmAnIdenticalRestoreAfterALostDeletionReply() = runTest {
        verifyRestore()
    }

    @Test
    fun theOriginalFileCannotConfirmAnIdenticalRestoreAfterAConfirmedDeletion() = runTest {
        verifyRestore(confirmed = true)
    }

    @Test
    fun theOriginalFileCannotConfirmAnAttemptThatNeverReachedDrive() = runTest {
        verifyRestore(attempt = Attempt.OFFLINE)
    }

    @Test
    fun onlyTheAttemptedVersionCanConfirmARestoreWhoseReplyWasLost() = runTest {
        verifyRestore(confirmed = true, attempt = Attempt.LOST_REPLY)
    }

    @Test
    fun anUpgradeCheckpointCannotBeReplacedByTheOriginalFileBeforeBackfill() = runTest {
        val original = phone()
        original.seed()
        original.sync()
        val ancestor = files.records.toMap()
        original.hikes.deleteHikeById("hill")
        original.sync()
        val deletion = files.records.toMap()
        val saved = original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        val upgraded = phone()
        upgraded.db.local.driveCheckpointDao().save(saved.copy(revision = ""))
        assertThat(importBackup(upgraded).restoredHikeCount).isEqualTo(1)

        files.records.clear()
        files.records.putAll(ancestor)
        repeat(2) { upgraded.expectRetry() }
        assertThat(files.records).isEqualTo(ancestor)
        val local = checkNotNull(upgraded.read())
        files.records.clear()
        files.records.putAll(deletion)
        repeat(2) { upgraded.sync() }
        assertThat(remote().hike).isEqualTo(local)
        assertThat(files.uploads).isEqualTo(3)
    }

    private enum class Attempt { NONE, OFFLINE, LOST_REPLY }

    private suspend fun TestScope.verifyRestore(confirmed: Boolean = false, attempt: Attempt = Attempt.NONE) {
        val original = phone()
        original.seed()
        original.sync()
        val ancestor = files.records.toMap()
        original.hikes.deleteHikeById("hill")
        if (confirmed) {
            original.sync()
            files.records.putAll(ancestor)
        } else {
            files.afterCreate = { throw IOException("Lost deletion reply") }
            original.expectRetry()
            files.afterCreate = {}
        }
        assertThat(files.records).hasSize(2)
        assertThat(importBackup(original).restoredHikeCount).isEqualTo(1)
        if (attempt != Attempt.NONE) interruptRestore(original, attempt)

        // No other phone has cleaned up. Only the original file appears in this listing.
        val complete = files.records.toMap()
        files.records.keys.retainAll(ancestor.keys)
        val local = checkNotNull(original.read())
        assertThat(remote().hike).isEqualTo(local)
        val revisions = original.db.portable.hikeRevisionDao()
        val receipt = checkNotNull(revisions.get("hill")?.appliedRevision)
        repeat(2) {
            original.expectRetry()
            assertThat(revisions.get("hill")?.appliedRevision).isEqualTo(receipt)
            assertThat(original.read()).isEqualTo(local)
            assertThat(files.records).isEqualTo(ancestor)
            original.loseCheckpoints()
        }

        files.records.putAll(complete)
        repeat(2) { original.sync() }
        assertThat(original.read()).isEqualTo(local)
        assertThat(remote().hike).isEqualTo(local)
        assertThat(files.uploads).isEqualTo(3)
    }

    private suspend fun interruptRestore(original: Phone, attempt: Attempt) {
        if (attempt == Attempt.OFFLINE) {
            files.beforeCreate = { throw IOException("Offline") }
        } else {
            files.afterCreate = { throw IOException("Lost restore reply") }
        }
        original.expectRetry()
        files.beforeCreate = {}
        files.afterCreate = {}
        assertThat(original.db.portable.hikeRevisionDao().get("hill")?.appliedRevision).contains(":pending:")
    }
}
