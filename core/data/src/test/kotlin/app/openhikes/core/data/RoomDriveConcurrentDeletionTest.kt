package app.openhikes.core.data

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveConcurrentDeletionTest : RoomDriveFixture() {
    @Test
    fun deletingTheRenameAfterAnotherPhoneCompactsTheFilesRetiresTheLastEdit() = runTest {
        val (first, second) = overlappingChanges()
        first.sync()
        assertThat(remote().hike?.customName).isEqualTo("Summit")
        second.sync()
        assertDeleted(first, second)
    }

    @Test
    fun deletingTheRenameBeforeCompactionHasTheSameOutcome() = runTest {
        val (first, second) = overlappingChanges()
        second.sync()
        assertDeleted(first, second)
    }

    @Test
    fun aLocalEditFromTheOriginalDeletingPhoneSurvivesAnIncomingTombstone() = runTest {
        val (first, second) = overlappingChanges()
        first.sync()
        first.hikes.updateCustomName("hill", "New trail")
        second.sync()
        assertThat(remote().hike).isNull()
        first.sync()
        second.sync()
        assertThat(remote().hike?.customName).isEqualTo("New trail")
        assertThat(second.read()).isEqualTo(first.read())
    }

    @Test
    fun anEditAfterCompactionSurvivesTheOtherPhonesDeletionEvenAfterCheckpointLoss() = runTest {
        val (first, second) = overlappingChanges()
        first.sync()
        first.loseCheckpoints()
        first.hikes.updateCustomName("hill", "New trail")
        first.sync()
        second.sync()
        first.sync()
        assertThat(remote().hike?.customName).isEqualTo("New trail")
        assertThat(first.read()).isEqualTo(remote().hike)
        assertThat(second.read()).isEqualTo(first.read())
    }

    private suspend fun TestScope.overlappingChanges(): Pair<Phone, Phone> {
        val (first, second) = paired()
        first.hikes.deleteHikeById("hill")
        second.hikes.updateCustomName("hill", "Summit")
        files.beforeCreate = {
            files.beforeCreate = {}
            second.sync()
        }
        first.sync()
        assertThat(files.records).hasSize(2)
        second.hikes.deleteHikeById("hill")
        return first to second
    }

    private suspend fun assertDeleted(first: Phone, second: Phone) {
        assertThat(remote().hike).isNull()
        first.sync()
        second.sync()
        assertThat(first.read()).isNull()
        assertThat(second.read()).isNull()
        assertThat(remote().hike).isNull()
    }
}
