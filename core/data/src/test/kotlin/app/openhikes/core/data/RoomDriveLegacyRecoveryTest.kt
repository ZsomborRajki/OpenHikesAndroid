package app.openhikes.core.data

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A recovery by an older app copied an archive without receipts, leaving the other database intact. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveLegacyRecoveryTest : RoomDriveFixture() {
    @Test
    fun aPhoneThatSawOnlyADeletionCannotPublishAnArchivedCopyOverIt() = runTest {
        val (original, deleting) = paired()
        val backup = checkNotNull(original.read())
        deleting.hikes.deleteHikeById("hill")
        deleting.sync()

        val witness = phone()
        witness.sync()
        val checkpoint = witness.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        assertThat(checkpoint.revision).isEmpty()
        assertThat(witness.read()).isNull()

        // Only the device-local checkpoint survived. The restored portable database
        // has neither the original receipt nor a newer import marker.
        val restored = phone()
        restored.db.local.driveCheckpointDao().save(checkpoint)
        restored.seed(backup)

        repeat(2) { restored.expectRetry() }
        assertThat(restored.read()).isEqualTo(backup)
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aLocalCopyThatAppearsDuringTheFirstDeletionReadCannotAcquireItsReceipt() = runTest {
        val original = phone()
        original.seed()
        original.sync()
        original.hikes.deleteHikeById("hill")
        original.sync()
        val late = phone()
        files.afterRead = { late.seed() }
        late.expectRetry()
        files.afterRead = {}
        late.expectRetry()
        assertThat(remote().hike).isNull()
        assertThat(late.read()).isNotNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun anUnmarkedCopyCouldHaveRemovedAPlaceOfflineBeforeTheUpgrade() = runTest {
        val original = phone()
        original.seed()
        original.sync()
        val restored = phone()
        val stale = original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        restored.db.local.driveCheckpointDao().save(stale)
        restored.seed()
        restored.places.deleteById("hill", "spring")
        original.walks.insert(walk("later"))
        original.sync()
        val cloud = remote()

        repeat(2) { restored.expectRetry() }
        assertThat(restored.places.getById("spring")).isNull()
        assertThat(remote()).isEqualTo(cloud)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun anEqualUnmarkedCopyCanReestablishAgreementAndMakeAnotherEdit() = runTest {
        val original = phone()
        original.seed()
        original.sync()
        val restored = phone()
        val stale = original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        restored.db.local.driveCheckpointDao().save(stale)
        restored.seed()
        restored.sync()
        assertThat(files.uploads).isEqualTo(1)

        restored.hikes.updateCustomName("hill", "After recovery")
        restored.sync()
        assertThat(remote().hike?.customName).isEqualTo("After recovery")
        assertThat(files.uploads).isEqualTo(2)
    }
}
