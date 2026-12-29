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
    fun aReimportCannotAdvanceTheJoinOrAPeersLaterDeletion() = runTest {
        val (writer, peer) = publishedJoin()
        assertThat(importBackup(writer).restoredHikeCount).isEqualTo(1)
        val local = checkNotNull(writer.read())
        writer.expectRetry()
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
