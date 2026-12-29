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
internal class RoomDriveAttemptTest : RoomDriveFixture() {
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
        val first = phone()
        first.seed()
        first.sync()
        first.hikes.updateCustomName("hill", "Morning")
        files.afterCreate = { throw IOException("Reply lost") }
        first.expectRetry()
        files.afterCreate = {}
        assertThat(files.records).hasSize(2)
        first.hikes.deleteHikeById("hill")
        first.loseCheckpoints()
        return first
    }
}
