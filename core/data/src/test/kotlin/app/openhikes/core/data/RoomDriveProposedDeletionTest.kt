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

/** Drive accepted the deletion, but the phone lost the reply before restoring a backup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveProposedDeletionTest : RoomDriveRestoreFixture() {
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
}
