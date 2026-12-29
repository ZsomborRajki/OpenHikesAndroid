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
internal class RoomDriveJoinedDeletionTest : RoomDriveRestoreFixture() {
    @Test
    fun aFailedJoinRetriesAlongsideAConcurrentRename() = runTest {
        verifyConcurrentRename(extraDeletion = false)
    }

    @Test
    fun aFailedJoinRetriesAlongsideAConcurrentRenameAndAnotherDeletion() = runTest {
        verifyConcurrentRename(extraDeletion = true)
    }

    private suspend fun TestScope.verifyConcurrentRename(extraDeletion: Boolean) {
        val (writer, peer) = paired()
        val base = remote()
        val sibling = DriveHike.changed("hill", null, base.version, "sibling")
        files.records[DriveFile("sibling", "hill")] = codec.encode(sibling)
        writer.hikes.deleteHikeById("hill")
        files.beforeCreate = { throw IOException("Offline") }
        writer.expectRetry()
        files.beforeCreate = {}
        writer.loseCheckpoints()
        if (!extraDeletion) {
            // An earlier receipt recorded only the joined proposal.
            val revisions = writer.db.portable.hikeRevisionDao()
            val receipt = checkNotNull(revisions.get("hill")?.appliedRevision)
            revisions.rememberSync("hill", receipt.substringBefore('+'))
        }
        val renamed = checkNotNull(base.hike).copy(customName = "Afternoon")
        val edit = DriveHike.changed("hill", renamed, base.version, "other")
        files.records[DriveFile("edit", "hill")] = codec.encode(edit)
        if (extraDeletion) {
            val extra = DriveHike.changed("hill", null, base.version, "extra")
            files.records[DriveFile("extra", "hill")] = codec.encode(extra)
        }
        var retried = false
        files.beforeCreate = {
            retried = true
            throw IOException("Offline")
        }
        writer.expectRetry()
        assertThat(retried).isTrue()
        files.beforeCreate = {}
        writer.loseCheckpoints()
        repeat(2) { writer.sync() }
        peer.sync()
        assertThat(remote().hike).isEqualTo(renamed)
        assertThat(remote().version.clock).containsEntry("phone-0", 2L)
        assertThat(remote().version.clock).containsKey("sibling")
        if (extraDeletion) assertThat(remote().version.clock).containsKey("extra")
        assertThat(writer.read()).isEqualTo(renamed)
        assertThat(peer.read()).isEqualTo(renamed)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun failedJoinsFromTheOriginalKeepTheDeletionThatAnotherPhoneRestored() = runTest {
        verifyJoin(accepted = false)
    }

    @Test
    fun aPeerCanRestoreTheJoinedDeletionAfterItsReplyWasLost() = runTest {
        verifyJoin(accepted = true)
    }

    @Test
    fun aFailedFirstJoinCanBeReproducedAndRestoredAfterLosingBothCheckpoints() = runTest {
        val (writer, peer) = paired()
        val base = remote()
        val sibling = DriveHike.changed("hill", null, base.version, "sibling")
        files.records[DriveFile("sibling", "hill")] = codec.encode(sibling)
        writer.hikes.deleteHikeById("hill")
        files.beforeCreate = { throw IOException("Offline") }
        writer.expectRetry()
        files.beforeCreate = {}
        writer.loseCheckpoints()
        loseReply(writer)
        peer.sync()
        assertThat(remote().version.clock).containsKey("sibling")
        assertThat(files.uploads).isEqualTo(2)
        writer.loseCheckpoints()
        assertThat(importBackup(peer).restoredHikeCount).isEqualTo(1)
        peer.sync()
        repeat(2) { writer.sync() }
        assertThat(writer.read()).isEqualTo(checkNotNull(peer.read()))
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun repeatedJoinsKeepTheFirstDeletionAndBindAReimportToOnlyItsVerifiedParent() = runTest {
        val (writer, peer) = paired()
        val base = remote()
        writer.hikes.deleteHikeById("hill")
        loseReply(writer)
        peer.sync()
        val deletion = files.records.toMap()
        var firstJoin = emptyMap<DriveFile, ByteArray>()
        repeat(8) { index ->
            writer.loseCheckpoints()
            files.records.clear()
            files.records.putAll(deletion)
            val sibling = DriveHike.changed("hill", null, base.version, "sibling-$index")
            files.records[DriveFile("sibling", "hill")] = codec.encode(sibling)
            loseReply(writer)
            if (index == 0) firstJoin = files.records.filterKeys { it !in deletion && it.id != "sibling" }
            // Refuse the ninth distinct send before displacing any earlier proof.
            assertThat(files.uploads).isEqualTo(minOf(index + 3, 9))
        }
        writer.loseCheckpoints()
        assertThat(importBackup(writer).restoredHikeCount).isEqualTo(1)
        val ambiguous = files.records.toMap()
        writer.expectRetry()
        assertThat(files.records).isEqualTo(ambiguous)
        files.records.clear()
        files.records.putAll(deletion)
        var attempted = false
        files.beforeCreate = {
            attempted = true
            throw IOException("Offline")
        }
        writer.expectRetry()
        assertThat(attempted).isTrue()
        files.beforeCreate = {}
        writer.loseCheckpoints()
        files.records.clear()
        files.records.putAll(firstJoin)
        writer.expectRetry()
        assertThat(files.records).isEqualTo(firstJoin)
        files.records.clear()
        files.records.putAll(deletion)
        repeat(2) { writer.sync() }
        assertThat(remote().hike).isEqualTo(checkNotNull(writer.read()))
        assertThat(remote().version.clock.keys).containsNoneIn((0..7).map { "sibling-$it" })
    }

    @Test
    fun aHikeDeletedBeforeEverSyncingNeedsNoDriveEvidence() = runTest {
        val writer = phone()
        writer.seed()
        writer.hikes.deleteHikeById("hill")
        writer.sync()
        assertThat(files.records).isEmpty()
    }

    private suspend fun TestScope.verifyJoin(accepted: Boolean) {
        val (writer, peer) = paired()
        val base = remote()
        val original = files.records.toMap()
        writer.hikes.deleteHikeById("hill")
        loseReply(writer)
        peer.sync()
        val deletion = files.records.toMap()
        writer.loseCheckpoints()
        val sibling = DriveHike.changed("hill", null, base.version, "sibling")
        val file = DriveFile("sibling", "hill")
        files.records.clear()
        files.records.putAll(if (accepted) deletion else original)
        files.records[file] = codec.encode(sibling)
        if (accepted) {
            loseReply(writer)
            peer.sync()
            assertThat(remote().version.clock).containsKey("sibling")
        } else {
            writer.failCheckpoint(expected = null)
            var attempts = 0
            files.beforeCreate = {
                attempts++
                throw IOException("Offline")
            }
            repeat(2) { writer.expectRetry() }
            files.beforeCreate = {}
            assertThat(attempts).isEqualTo(2)
            files.records.clear()
            files.records.putAll(deletion)
        }
        writer.loseCheckpoints()
        assertThat(importBackup(peer).restoredHikeCount).isEqualTo(1)
        peer.hikes.updateCustomName("hill", "Afternoon")
        peer.sync()
        if (!accepted) files.records[file] = codec.encode(sibling)
        repeat(2) { writer.sync() }
        peer.sync()
        assertThat(writer.read()).isEqualTo(checkNotNull(peer.read()))
        assertThat(remote().hike?.customName).isEqualTo("Afternoon")
        assertThat(remote().version.clock).containsKey("sibling")
    }

    @Test
    fun anEmptyListingCannotSettleAnOfflineDeletionAfterCheckpointLoss() = runTest {
        val (writer, _) = paired()
        verifyEmpty(writer)
    }

    @Test
    fun anEmptyListingCannotSettleADeletionAfterALostFirstReply() = runTest {
        val writer = phone()
        writer.seed()
        loseReply(writer)
        verifyEmpty(writer)
    }

    private suspend fun verifyEmpty(writer: Phone) {
        val complete = files.records.toMap()
        writer.hikes.deleteHikeById("hill")
        writer.loseCheckpoints()
        files.records.clear()
        repeat(2) { writer.expectRetry() }
        assertThat(files.records).isEmpty()
        files.records.putAll(complete)
        repeat(2) { writer.sync() }
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    private suspend fun loseReply(writer: Phone) {
        files.afterCreate = { throw IOException("Lost reply") }
        writer.expectRetry()
        files.afterCreate = {}
    }
}
