package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
import com.google.common.truth.Truth.assertThat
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
