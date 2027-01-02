package app.openhikes.core.data

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDrivePublishedJoinTest : RoomDriveRestoreFixture() {
    @Test
    fun theJoinAloneSettlesTheDeletionAfterLosingTheReplyAndCheckpoint() = runTest {
        val (writer, peer) = publishedJoin()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isEqualTo(checkNotNull(peer.read()))
        assertThat(files.uploads).isEqualTo(4)
    }

    @Test
    fun aNewEditAfterTheJoinSurvivesCheckpointLoss() = runTest {
        val (writer, peer) = publishedJoin()
        peer.hikes.updateCustomName("hill", "Evening")
        peer.walks.insert(walk("later"))
        peer.sync()
        val latest = remote()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isEqualTo(checkNotNull(peer.read()))
        assertThat(remote()).isEqualTo(latest)
        assertThat(files.uploads).isEqualTo(5)
    }

    @Test
    fun aReimportJoinsThePublishedJoin() = runTest {
        val (writer, peer) = publishedJoin()
        assertThat(importBackup(writer).restoredHikeCount).isEqualTo(1)
        writer.sync()
        peer.sync()
        assertThat(writer.read()?.customName).isEqualTo("Afternoon")
        assertSettled(writer, peer)
    }

    @Test
    fun aReimportCannotAdvanceAPeersLaterDeletion() = runTest {
        val (writer, peer) = publishedJoin()
        assertThat(importBackup(writer).restoredHikeCount).isEqualTo(1)
        val local = checkNotNull(writer.read())
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        repeat(2) { writer.expectRetry() }
        assertThat(writer.read()).isEqualTo(local)
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(5)
    }

    @Test
    fun aFailedCreateReplaysOnlyTheOriginalDeletionWhenThePeerAlreadyReplacedItsBase() = runTest {
        val (writer, peer) = concurrentRename()
        files.beforeCreate = { throw IOException("Offline") }
        writer.expectRetry()
        files.beforeCreate = {}
        writer.loseCheckpoints()
        repeat(2) { writer.sync() }
        peer.sync()
        assertThat(writer.read()).isEqualTo(checkNotNull(peer.read()))
        assertThat(remote().version.clock).containsExactly("phone-0", 2L, "phone-1", 2L)
        assertThat(remote().hike?.customName).isEqualTo("Afternoon")
        assertThat(files.uploads).isEqualTo(4)
    }

    @Test
    fun aCheckpointFailureCanRetryAlongsideANewerEditAndLoseTheReplyAgain() = runTest {
        val (writer, peer) = concurrentRename()
        writer.failCheckpoint(expected = null)
        writer.loseCheckpoints()
        peer.hikes.updateCustomName("hill", "Evening")
        peer.sync()
        files.afterCreate = { throw IOException("Lost reply") }
        writer.expectRetry()
        files.afterCreate = {}
        peer.sync()
        val receipt = checkNotNull(writer.db.portable.hikeRevisionDao().get("hill")?.appliedRevision)
        assertThat(receipt).doesNotContain("phone-")
        assertThat(receipt).doesNotContain("Evening")
        writer.loseCheckpoints()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isEqualTo(checkNotNull(peer.read()))
        assertThat(remote().version.clock).containsExactly("phone-0", 2L, "phone-1", 3L)
        assertThat(remote().hike?.customName).isEqualTo("Evening")
        assertThat(files.uploads).isEqualTo(5)
    }

    @Test
    fun aRestoreSettlesAfterItsDeletionLandedBesideAnEdit() = runTest {
        for (loseCheckpoint in listOf(false, true)) {
            for (walk in listOf(false, true)) {
                files.wipe()
                val (phone, peer) = deletedBesideARename()
                importBackup(phone)
                if (walk) phone.walks.insert(walk("evening-$loseCheckpoint"))
                if (loseCheckpoint) phone.loseCheckpoints()
                phone.sync()
                peer.sync()
                assertWithMessage("$loseCheckpoint $walk").that(phone.read()?.customName).isEqualTo("Ridge")
                assertThat(phone.read()?.walks).hasSize(if (walk) 2 else 1)
                assertSettled(phone, peer)
            }
        }
    }

    @Test
    fun aRestoreSettlesIfARecoveryForkSentItsDeletion() = runTest {
        val (phone, peer) = deletedBesideARename(loseCheckpoint = true)
        importBackup(phone)
        phone.sync()
        peer.sync()
        assertThat(phone.read()?.customName).isEqualTo("Ridge")
        assertSettled(phone, peer)
    }

    @Test
    fun aRestoreBesideTheJoinIsRepeatedAfterAFailedUpload() = runTest {
        for (landed in listOf(false, true)) {
            files.wipe()
            val (phone, peer) = deletedBesideARename()
            importBackup(phone)
            phone.walks.insert(walk("evening-$landed"))
            val fail: suspend () -> Unit = { throw IOException("No connection") }
            if (landed) files.afterCreate = { fail() } else files.beforeCreate = fail
            phone.expectRetry()
            files.beforeCreate = {}
            files.afterCreate = {}
            phone.sync()
            peer.sync()
            assertWithMessage("$landed").that(phone.read()?.walks).hasSize(2)
            assertThat(phone.read()?.customName).isEqualTo("Ridge")
            assertSettled(phone, peer)
        }
    }

    /** The listing is older than the join, so it does not show yet whether the deletion arrived. */
    @Test
    fun aRestoreWaitsForTheJoinToBeListed() = runTest {
        val (phone, peer) = paired()
        peer.hikes.updateCustomName("hill", "Ridge")
        peer.sync()
        val older = files.records.toMap()
        phone.hikes.deleteHikeById("hill")
        phone.loseReply()
        importBackup(phone)
        val complete = files.records.toMap()
        files.records.keys.retainAll(older.keys)
        repeat(2) { phone.expectRetry() }
        assertThat(files.records).isEqualTo(older)
        files.records.putAll(complete)
        phone.sync()
        peer.sync()
        assertThat(phone.read()?.customName).isEqualTo("Ridge")
        assertSettled(phone, peer)
    }

    private suspend fun TestScope.deletedBesideARename(loseCheckpoint: Boolean = false): Pair<Phone, Phone> {
        val (phone, peer) = paired()
        peer.hikes.updateCustomName("hill", "Ridge")
        peer.sync()
        phone.hikes.deleteHikeById("hill")
        if (loseCheckpoint) {
            files.beforeCreate = { throw IOException("Offline") }
            phone.expectRetry()
            files.beforeCreate = {}
            phone.loseCheckpoints()
        }
        phone.loseReply()
        return phone to peer
    }

    private suspend fun Phone.loseReply() {
        files.afterCreate = { throw IOException("Lost reply") }
        expectRetry()
        files.afterCreate = {}
    }

    private suspend fun assertSettled(first: Phone, second: Phone) {
        val uploads = files.uploads
        first.sync()
        second.sync()
        assertThat(files.uploads).isEqualTo(uploads)
        assertThat(first.read()).isEqualTo(second.read())
        assertThat(remote().hike).isEqualTo(first.read())
    }

    private suspend fun TestScope.concurrentRename(): Pair<Phone, Phone> {
        val (writer, peer) = paired()
        peer.hikes.updateCustomName("hill", "Morning")
        peer.sync()
        writer.sync()
        writer.hikes.deleteHikeById("hill")
        peer.hikes.updateCustomName("hill", "Afternoon")
        peer.sync()
        return writer to peer
    }

    private suspend fun TestScope.publishedJoin(): Pair<Phone, Phone> {
        val (writer, peer) = concurrentRename()
        files.afterCreate = { throw IOException("Lost reply") }
        writer.expectRetry()
        files.afterCreate = {}
        peer.sync()
        assertThat(remote().version.clock).containsExactly("phone-0", 2L, "phone-1", 2L)
        assertThat(remote().hike?.customName).isEqualTo("Afternoon")
        writer.loseCheckpoints()
        return writer to peer
    }
}
