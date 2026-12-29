package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.model.DriveConnection
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveDeletionWitnessTest : RoomDriveRestoreFixture() {
    @Test
    fun aLegacyRestoreCanIgnoreAnAncestorButNeverAConcurrentRename() = runTest {
        val original = phone()
        original.seed()
        original.sync()
        val stale = files.records.toMap()
        val ancestor = remote()
        original.hikes.deleteHikeById("hill")
        original.sync()
        val saved = original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        val upgraded = phone()
        upgraded.db.local.driveCheckpointDao().save(saved.copy(revision = ""))
        assertThat(importBackup(upgraded).restoredHikeCount).isEqualTo(1)

        files.records.putAll(stale)
        val rename = DriveFile("rename", "hill")
        val renamed = checkNotNull(ancestor.hike).copy(customName = "Summit")
        files.records[rename] = codec.encode(DriveHike.changed("hill", renamed, ancestor.version, "other"))
        val listing = files.records.toMap()
        upgraded.expectRetry()
        assertThat(files.records).isEqualTo(listing)
        files.records.remove(rename)
        repeat(2) { upgraded.sync() }
        assertThat(remote().hike).isEqualTo(checkNotNull(upgraded.read()))
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aRecoveredArchiveCannotAgreeWithTheOriginalAfterCheckpointIdentifiersWereCleared() = runTest {
        verifyRecovery { original ->
            val saved = original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
            val recovered = phone()
            recovered.db.local.driveCheckpointDao().save(saved.copy(revision = "", fileId = ""))
            assertThat(importBackup(recovered, recovering = true).restoredHikeCount).isEqualTo(1)
            recovered
        }
    }

    @Test
    fun anOlderReplacementLibraryCannotAgreeWithTheOriginalOverADeletingPhonesCheckpoint() = runTest {
        verifyRecovery { original ->
            val saved = original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
            assertThat(saved.revision).isNotEmpty()
            val recovered = phone()
            recovered.db.local.driveCheckpointDao().save(saved)
            recovered.seed()
            recovered
        }
    }

    @Test
    fun aPreRecoveryReceiptRejectsEvenAnOriginalWithAdditionalWalks() = runTest {
        verifyRecovery {
            val witness = phone()
            witness.sync()
            witness.loseCheckpoints()
            val older = trail.copy(walks = emptyList())
            assertThat(importBackup(witness, recovering = true, archive = older).restoredHikeCount).isEqualTo(1)
            witness
        }
    }

    private suspend fun TestScope.verifyRecovery(recover: suspend (Phone) -> Phone) {
        val original = phone()
        original.seed()
        original.sync()
        val stale = files.records.toMap()
        original.hikes.deleteHikeById("hill")
        original.sync()
        val recovered = recover(original)
        val local = checkNotNull(recovered.read())
        rejectStale(recovered, stale)
        repeat(2) { recovered.expectRetry() }
        assertThat(recovered.read()).isEqualTo(local)
        assertThat(remote().hike).isNull()
        assertThat(importBackup(original).restoredHikeCount).isEqualTo(1)
        original.sync()
        recovered.sync()
        assertThat(recovered.read()).isEqualTo(remote().hike)
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aDeletingPhoneCannotPullTheOriginalAfterCheckpointLoss() = runTest {
        verifyAbsent { original, _ -> original }
    }

    @Test
    fun aRemoteWitnessCannotPullTheOriginalAfterCheckpointLoss() = runTest {
        verifyAbsent { _, _ -> phone().also { it.sync() } }
    }

    @Test
    fun aRemoteWitnessCannotPullTheOriginalWithItsCheckpoint() = runTest {
        verifyAbsent(loseCheckpoint = false) { _, _ -> phone().also { it.sync() } }
    }

    @Test
    fun aRemoteWitnessStillChecksItsCheckpointAfterOtherAccountsEvictTheReceipt() = runTest {
        verifyAbsent(loseCheckpoint = false) { _, _ ->
            val witness = phone()
            witness.sync()
            repeat(8) {
                witness.sync(DriveConnection(files.account.copy(id = "account-$it"), "writer-$it"))
            }
            witness
        }
    }

    @Test
    fun deletingThePhotoProtectedCopyCannotBringBackTheOriginalAfterCheckpointLoss() = runTest {
        verifyAbsent { _, other ->
            other.photos.insert(photo())
            other.sync()
            assertThat(other.read()).isNotNull()
            other.hikes.deleteHikeById("hill")
            other
        }
    }

    private suspend fun TestScope.verifyAbsent(
        loseCheckpoint: Boolean = true,
        witness: suspend (Phone, Phone) -> Phone
    ) {
        val (original, other) = paired()
        val stale = files.records.toMap()
        original.hikes.deleteHikeById("hill")
        original.sync()
        val absent = witness(original, other)
        if (loseCheckpoint) absent.loseCheckpoints()
        rejectStale(absent, stale)
        repeat(2) { absent.sync() }
        assertThat(absent.read()).isNull()
        restoreAndSync(original)
        absent.sync()
        assertThat(absent.read()).isEqualTo(remote().hike)
        assertThat(files.uploads).isEqualTo(3)
    }

    private suspend fun rejectStale(witness: Phone, stale: Map<DriveFile, ByteArray>) {
        val deletion = files.records.toMap()
        val revisions = witness.db.portable.hikeRevisionDao()
        val receipt = revisions.get("hill")
        files.records.clear()
        files.records.putAll(stale)
        repeat(2) { witness.expectRetry() }
        assertThat(revisions.get("hill")).isEqualTo(receipt)
        assertThat(files.records).isEqualTo(stale)
        assertThat(files.uploads).isEqualTo(2)
        files.records.clear()
        files.records.putAll(deletion)
    }

    @Test
    fun theExactDeletionWithAConcurrentRenameResolvesEvenAfterLosingThePhotoCheckpoint() = runTest {
        val (first, second) = paired()
        val original = remote()
        second.photos.insert(photo())
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.sync()
        second.loseCheckpoints()
        val renamed = checkNotNull(original.hike).copy(customName = "Summit")
        val sibling = DriveHike.changed("hill", renamed, original.version, "other")
        files.records[DriveFile("rename", "hill")] = codec.encode(sibling)
        repeat(2) { second.sync() }
        assertThat(second.read()).isEqualTo(renamed)
        assertThat(second.photos.getById("picture")).isEqualTo(photo())
        assertThat(remote().hike).isEqualTo(renamed)
        assertThat(files.uploads).isEqualTo(3)
    }
}
