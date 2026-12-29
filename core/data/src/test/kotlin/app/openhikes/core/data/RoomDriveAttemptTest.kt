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
internal class RoomDriveAttemptTest : RoomDriveFixture() {
    @Test
    fun aCompactedDeletionSettlesTheRenameWithoutLosingAConcurrentEdit() = runTest {
        val writer = lostRename()
        val base = codec.decode("hill", files.records.values.first())
        val peer = phone()
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val renamed = checkNotNull(base.hike).copy(customName = "Afternoon")
        val edit = DriveHike.changed("hill", renamed, base.version, "other")
        files.records[DriveFile("edit", "hill")] = codec.encode(edit)
        peer.sync()
        val join = remote()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isEqualTo(renamed)
        assertThat(remote()).isEqualTo(join)
    }

    @Test
    fun aSiblingDeletionCannotSettleTheDeletionOfAHiddenRename() = runTest {
        val (writer, peer) = paired()
        writer.hikes.updateCustomName("hill", "Morning")
        files.afterCreate = { throw IOException("Lost reply") }
        writer.expectRetry()
        files.afterCreate = {}
        val accepted = files.records.entries.last().toPair()
        files.records.remove(accepted.first)
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        writer.hikes.deleteHikeById("hill")
        writer.loseCheckpoints()
        val revisions = writer.db.portable.hikeRevisionDao()
        val before = revisions.get("hill")
        val sibling = files.records.toMap()
        files.records.clear()
        writer.expectRetry()
        files.records.putAll(sibling)
        repeat(2) {
            writer.expectRetry()
            assertThat(revisions.get("hill")).isEqualTo(before)
            assertThat(files.records).isEqualTo(sibling)
            assertThat(writer.db.local.driveCheckpointDao().forAccount(files.account.id)).isEmpty()
        }
        files.records += accepted
        repeat(2) { writer.sync() }
        peer.sync()
        assertThat(writer.read()).isNull()
        assertThat(peer.read()).isNull()
        assertThat(remote().hike).isNull()
        assertThat(remote().version.covers(codec.decode("hill", accepted.second).version)).isTrue()
    }

    @Test
    fun aDeletionCoveringTheHiddenRenameCanSettleBothDeletions() = runTest {
        val writer = lostRename()
        val peer = phone()
        peer.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        val deletion = remote()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isNull()
        assertThat(remote()).isEqualTo(deletion)
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aRepeatedAttemptChecksForEditsDuringDownloadBeforeSending() = runTest {
        val (first, second) = paired()
        first.hikes.updateCustomName("hill", "Earlier title")
        files.beforeCreate = { throw IOException("No connection") }
        first.expectRetry()
        files.beforeCreate = {}
        files.afterRead = { first.hikes.updateCustomName("hill", "Later title") }

        first.expectRetry()
        assertThat(files.uploads).isEqualTo(1)
        files.afterRead = {}
        first.sync()
        second.sync()
        assertThat(second.read()?.customName).isEqualTo("Later title")
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aRestoreDuringDownloadPreventsPublishingAnObsoleteDeletion() = runTest {
        val (first, second) = paired()
        first.hikes.deleteHikeById("hill")
        first.loseCheckpoints()
        files.afterRead = { first.seed(trail.copy(customName = "Restored")) }

        first.expectRetry()
        assertThat(files.uploads).isEqualTo(1)
        files.afterRead = {}
        first.sync()
        second.sync()
        assertThat(second.read()?.customName).isEqualTo("Restored")
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun recoveringAPublishedRenameDoesNotReviveItWhenAnotherPhoneDeletesItDuringRetry() = runTest {
        val first = publishedRename()
        val second = phone()
        val rename = files.records.keys.last()
        first.loseCheckpoints()
        files.afterRead = { file ->
            if (file == rename) {
                files.afterRead = {}
                second.sync()
                assertThat(second.read()?.customName).isEqualTo("Morning")
                second.hikes.deleteHikeById("hill")
                second.sync()
            }
        }
        first.sync()
        first.sync()
        second.sync()
        assertThat(first.read()).isNull()
        assertThat(second.read()).isNull()
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun anAttemptSupersededByADeletionStillProvesTheRenameReachedDrive() = runTest {
        val first = publishedRename()
        val second = phone()
        second.sync()
        second.hikes.deleteHikeById("hill")
        files.afterCreate = { throw IOException("Reply lost") }
        second.expectRetry()
        files.afterCreate = {}
        assertThat(files.records).hasSize(2)

        first.loseCheckpoints()
        first.sync()
        assertThat(first.read()).isNull()
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun undoingAnUnacknowledgedRenameWaitsForProofAndThenRetiresIt() = runTest {
        val first = publishedRename()
        first.hikes.updateCustomName("hill", null)
        first.loseCheckpoints()
        val attempt = files.records.entries.last().toPair()
        files.records.remove(attempt.first)
        first.expectRetry()
        assertThat(first.read()?.customName).isNull()
        files.records.clear()
        first.expectRetry()
        files.records += attempt
        repeat(2) { first.sync() }
        val original = checkNotNull(first.read())
        assertThat(original.customName).isNull()
        assertThat(remote().hike).isEqualTo(original)
        assertThat(remote().version.covers(codec.decode("hill", attempt.second).version)).isTrue()
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aWalkAddedAfterThePublishedRenameStillReachesDrive() = runTest {
        val first = publishedRename()
        first.loseCheckpoints()
        first.walks.insert(walk("later"))
        first.sync()
        assertThat(remote().hike?.walks?.map { it.id }).containsExactly("outing", "later")
        assertThat(remote().hike).isEqualTo(first.read())
    }

    @Test
    fun deletingAnUnacknowledgedRenameRetiresItEvenWithItsOriginalStillListed() = runTest {
        val first = lostRename()
        first.sync()
        assertThat(first.read()).isNull()
        assertThat(remote().hike).isNull()
    }

    @Test
    fun aCompactedRenameCanStillBeRetiredAfterBothPhonesDeleteIt() = runTest {
        val (first, second) = paired()
        second.hikes.deleteHikeById("hill")
        first.hikes.updateCustomName("hill", "Morning")
        files.beforeCreate = {
            files.beforeCreate = {}
            second.sync()
            files.afterCreate = { throw IOException("Reply lost") }
        }
        first.expectRetry()
        files.afterCreate = {}
        first.hikes.deleteHikeById("hill")
        first.loseCheckpoints()
        second.sync()
        assertThat(remote().hike?.customName).isEqualTo("Morning")
        first.sync()
        second.sync()
        assertThat(first.read()).isNull()
        assertThat(second.read()).isNull()
        assertThat(remote().hike).isNull()
    }

    @Test
    fun aFailedDeletionRetryKeepsTheAttemptEvenWhenOnlyTheRenameRemains() = runTest {
        val first = lostRename()
        phone().sync()
        assertThat(remote().hike?.customName).isEqualTo("Morning")
        files.beforeCreate = { throw IOException("No connection") }
        first.expectRetry()
        files.beforeCreate = {}
        first.loseCheckpoints()
        first.sync()
        assertThat(first.read()).isNull()
        assertThat(remote().hike).isNull()
    }

    @Test
    fun anUnsentRenameDoesNotPreventDeletingTheConfirmedOriginal() = runTest {
        val first = phone()
        first.seed()
        first.sync()
        first.hikes.updateCustomName("hill", "Morning")
        files.beforeCreate = { throw IOException("No connection") }
        first.expectRetry()
        files.beforeCreate = {}
        first.hikes.deleteHikeById("hill")
        first.loseCheckpoints()
        first.sync()
        assertThat(first.read()).isNull()
        assertThat(remote().hike).isNull()
    }

    @Test
    fun aMissingAttemptDefersDeletionEvenWhenTheOriginalIsListedWithANewerEdit() = runTest {
        val first = lostRename()
        val original = files.records.entries.first().toPair()
        val attempt = files.records.entries.last().toPair()
        val second = phone()
        second.sync()
        second.hikes.updateCustomName("hill", "Evening")
        second.sync()
        files.records += original
        val listing = files.records.toMap()
        repeat(2) {
            first.expectRetry()
            assertThat(first.read()).isNull()
            assertThat(files.records).isEqualTo(listing)
        }

        files.records += attempt
        first.sync()
        assertThat(remote().hike?.customName).isEqualTo("Evening")
        assertThat(first.read()).isEqualTo(second.read())
    }

    private suspend fun TestScope.lostRename(): Phone {
        val first = publishedRename()
        first.hikes.deleteHikeById("hill")
        first.loseCheckpoints()
        return first
    }

    private suspend fun TestScope.publishedRename(): Phone {
        val first = phone()
        first.seed()
        first.sync()
        first.hikes.updateCustomName("hill", "Morning")
        files.afterCreate = { throw IOException("Reply lost") }
        first.expectRetry()
        files.afterCreate = {}
        assertThat(files.records).hasSize(2)
        return first
    }
}
