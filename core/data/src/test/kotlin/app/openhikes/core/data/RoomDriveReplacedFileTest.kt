package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveHike
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Another phone syncs while this one is still reading the files it listed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveReplacedFileTest : RoomDriveFixture() {
    @Test
    fun aFileReplacedDuringThePassArrivesInThatPassWithTheOthers() = runTest {
        val newPhone = withThreeHikesOnDrive()
        val old = files.records.keys.single { it.hikeId == "lake" }
        val before = codec.decode("lake", files.records.getValue(old))
        val renamed = DriveHike.changed("lake", before.hike?.copy(customName = "Shore"), before.version, "other")
        files.afterRead = {
            files.afterRead = {}
            files.records.remove(old)
            files.gone += old
            files.records[DriveFile("newer", "lake")] = codec.encode(renamed)
        }
        newPhone.sync()
        assertThat(newPhone.names()).containsExactly("hill", null, "lake", "Shore", "peak", null)
        assertThat(files.lists).isEqualTo(LISTS_BEFORE + 2)
        newPhone.sync()
        assertThat(files.lists).isEqualTo(LISTS_BEFORE + 3)
    }

    @Test
    fun aFileThatStaysMissingHoldsBackOnlyItsOwnHike() = runTest {
        val newPhone = withThreeHikesOnDrive()
        files.gone += files.records.keys.single { it.hikeId == "lake" }
        newPhone.expectRetry()
        assertThat(newPhone.names()).containsExactly("hill", null, "peak", null)
        assertThat(files.lists).isEqualTo(LISTS_BEFORE + 2)
        assertThat(files.records).hasSize(3)
        files.gone.clear()
        newPhone.sync()
        assertThat(newPhone.names().keys).containsExactly("hill", "lake", "peak")
    }

    private suspend fun TestScope.withThreeHikesOnDrive(): Phone {
        val oldPhone = phone()
        for (id in listOf("hill", "lake", "peak")) oldPhone.seed(hike(id))
        oldPhone.sync()
        return phone()
    }

    private fun hike(id: String): ArchivedHike = trail.copy(id = id, places = emptyList(), walks = emptyList())

    private suspend fun Phone.names() = hikes.getAllFinishedHikes().associate { it.id to it.customName }

    private companion object {
        const val LISTS_BEFORE = 1
    }
}
