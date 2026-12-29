package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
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
internal class RoomDriveRetainedPhotoTest : RoomDriveRestoreFixture() {
    @Test
    fun acceptsAnIdenticalRestore() = runTest { verifyRestore(trail) }

    @Test
    fun acceptsAnIdenticalRestoreAfterCheckpointLoss() = runTest { verifyRestore(trail, loseCheckpoint = true) }

    @Test
    fun acceptsAnIdenticalRestoreAfterRevertingAnEdit() = runTest { verifyRestore(trail, revert = true) }

    @Test
    fun acceptsAnIdenticalRestoreAfterRevertingAnEditAndLosingTheCheckpoint() = runTest {
        verifyRestore(trail, loseCheckpoint = true, revert = true)
    }

    private val trimmed = trail.copy(route = trail.route.take(2))

    @Test
    fun acceptsATrimmedRestore() = runTest { verifyRestore(trimmed) }

    @Test
    fun acceptsATrimmedRestoreAfterCheckpointLoss() = runTest { verifyRestore(trimmed, loseCheckpoint = true) }

    @Test
    fun acceptsATrimmedRestoreAfterRevertingAnEdit() = runTest { verifyRestore(trimmed, revert = true) }

    @Test
    fun acceptsATrimmedRestoreAfterRevertingAnEditAndLosingTheCheckpoint() = runTest {
        verifyRestore(trimmed, loseCheckpoint = true, revert = true)
    }

    @Test
    fun deletingTheProtectedCopyAndImportingTheSameHikeIsADeliberateRestore() = runTest {
        val (first, second) = paired()
        second.photos.insert(photo())
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.sync()
        second.hikes.deleteHikeById("hill")
        assertThat(importBackup(second).restoredHikeCount).isEqualTo(1)
        second.loseCheckpoints()
        second.sync()
        assertThat(remote().hike).isEqualTo(checkNotNull(second.read()))
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aLocalEditStillAdvancesTheExactDeletion() = runTest {
        val (first, second) = paired()
        second.photos.insert(photo())
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.sync()
        second.hikes.updateCustomName("hill", "New name")
        second.sync()
        assertThat(remote().hike?.customName).isEqualTo("New name")
        assertThat(second.photos.getById("picture")).isEqualTo(photo())
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aLocalFollowEditKeepsAConcurrentRenameBesideTheDeletion() = runTest {
        val retained = retainedWithSibling()
        retained.hikes.updateAutoFollowEnabled("hill", false)
        repeat(2) { retained.sync() }
        assertThat(remote().hike?.customName).isEqualTo("Summit")
        assertThat(remote().hike?.autoFollowEnabled).isFalse()
        assertThat(retained.read()).isEqualTo(remote().hike)
        assertThat(retained.photos.getById("picture")).isEqualTo(photo())
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun aLocalWalkKeepsTheRenameAfterAnotherPhoneCompactsTheDeletion() = runTest {
        val retained = retainedWithSibling()
        retained.walks.insert(walk("local"))
        phone().sync()
        assertThat(remote().hike?.customName).isEqualTo("Summit")
        repeat(2) { retained.sync() }
        assertThat(remote().hike?.customName).isEqualTo("Summit")
        assertThat(remote().hike?.walks?.map { it.id }).containsExactly("outing", "local")
        assertThat(retained.read()).isEqualTo(remote().hike)
        assertThat(files.uploads).isEqualTo(4)
    }

    @Test
    fun aLocalRenameKeepsAConcurrentWalkThroughAStaleListingAndFailedUpload() = runTest {
        val retained = retainedWithSibling(walk = true)
        retained.hikes.updateCustomName("hill", "New title")
        val deletion = files.records.keys.single { it.id != "sibling" }
        val record = checkNotNull(files.records.remove(deletion))
        retained.expectRetry()
        files.records[deletion] = record
        files.beforeCreate = { throw IOException("Offline") }
        retained.expectRetry()
        files.beforeCreate = {}
        repeat(2) { retained.sync() }
        assertThat(remote().hike?.customName).isEqualTo("New title")
        assertThat(remote().hike?.walks?.map { it.id }).containsExactly("outing", "remote")
        assertThat(retained.read()).isEqualTo(remote().hike)
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun competingRenamesWithNoEvidenceOfTheOriginalNameStaySeparate() = runTest {
        val retained = retainedWithSibling()
        retained.hikes.updateCustomName("hill", "Different title")
        val listing = files.records.toMap()
        repeat(2) { retained.expectRetry() }
        assertThat(files.records).isEqualTo(listing)
        assertThat(retained.read()?.customName).isEqualTo("Different title")
    }

    @Test
    fun aNewerDeletionBesideAConcurrentRenameCannotAuthorizeAnEdit() = runTest {
        val retained = retainedWithSibling()
        retained.hikes.updateAutoFollowEnabled("hill", false)
        val rename = DriveFile("sibling", "hill")
        val record = checkNotNull(files.records.remove(rename))
        val fresh = DriveHike.changed("hill", trail, remote().version, "later")
        val deletion = DriveHike.changed("hill", null, fresh.version, "later")
        files.records[DriveFile("newer", "hill")] = codec.encode(deletion)
        files.records[rename] = record
        val listing = files.records.toMap()
        repeat(2) { retained.expectRetry() }
        assertThat(files.records).isEqualTo(listing)
        assertThat(retained.read()?.autoFollowEnabled).isFalse()
    }

    @Test
    fun anEditedArchiveReplacingTheRetainedRowCannotAdvanceAConcurrentRename() = runTest {
        val retained = retainedWithSibling()
        retained.hikes.deleteHikeById("hill")
        assertThat(importBackup(retained).restoredHikeCount).isEqualTo(1)
        retained.hikes.updateAutoFollowEnabled("hill", false)
        val listing = files.records.toMap()
        repeat(2) { retained.expectRetry() }
        assertThat(files.records).isEqualTo(listing)
    }

    private suspend fun TestScope.retainedWithSibling(walk: Boolean = false): Phone {
        val (first, second) = paired()
        val original = remote()
        second.photos.insert(photo())
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.sync()
        val hike = checkNotNull(original.hike)
        val edited = if (walk) {
            hike.copy(walks = hike.walks + hike.walks.single().copy(id = "remote", startedAtEpochMillis = 12L))
        } else {
            hike.copy(customName = "Summit")
        }
        val sibling = DriveHike.changed("hill", edited, original.version, "other")
        files.records[DriveFile("sibling", "hill")] = codec.encode(sibling)
        return second
    }

    private suspend fun TestScope.verifyRestore(
        archive: ArchivedHike,
        loseCheckpoint: Boolean = false,
        revert: Boolean = false
    ) {
        val (first, second) = paired()
        val original = files.records.toMap()
        second.photos.insert(photo())
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.sync()
        assertThat(second.read()).isNotNull()
        assertThat(remote().hike).isNull()
        if (revert) {
            second.hikes.updateAutoFollowEnabled("hill", false)
            second.hikes.updateAutoFollowEnabled("hill", true)
        }
        if (loseCheckpoint) second.loseCheckpoints()
        val deletion = files.records.toMap()
        files.records.clear()
        files.records.putAll(original)
        second.expectRetry()
        assertThat(files.records).isEqualTo(original)
        files.records.clear()
        files.records.putAll(deletion)
        assertThat(importBackup(first, archive = archive).restoredHikeCount).isEqualTo(1)
        first.sync()
        val accepted = checkNotNull(remote().hike)
        repeat(2) { second.sync() }
        assertThat(second.read()).isEqualTo(accepted)
        assertThat(second.photos.getById("picture")).isEqualTo(photo())
        assertThat(remote().hike).isEqualTo(accepted)
        assertThat(files.uploads).isEqualTo(3)
    }
}
