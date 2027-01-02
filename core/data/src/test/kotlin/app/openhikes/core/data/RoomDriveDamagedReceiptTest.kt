package app.openhikes.core.data

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** No build writes a receipt without its account. If one is ever found, only that hike waits for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveDamagedReceiptTest : RoomDriveFixture() {
    @Test
    fun aDeletionIsNotForgottenAndOtherHikesSync() = runTest {
        for (damage in damaged) {
            files.wipe()
            val (writer, _) = paired()
            writer.seed(trail.copy(id = "lake", places = emptyList(), walks = emptyList()))
            writer.hikes.deleteHikeById("hill")
            writer.remember(damage)
            val hill = files.records.toMap()

            writer.expectRetry()

            assertWithMessage(damage).that(writer.read()).isNull()
            assertThat(files.records).containsAtLeastEntriesIn(hill)
            assertThat(files.records.keys.map { it.hikeId }).containsExactly("hill", "lake")
            assertThat(writer.receipts()).isEqualTo(damage)
        }
    }

    @Test
    fun anEditIsNotPublishedAsANewHike() = runTest {
        val (writer, _) = paired()
        writer.hikes.updateCustomName("hill", "Ridge")
        writer.remember(damaged.first())
        writer.loseCheckpoints()
        files.wipe()

        writer.expectRetry()

        assertThat(files.records).isEmpty()
        assertThat(writer.read()?.customName).isEqualTo("Ridge")
    }

    @Test
    fun aHikeWithAReceiptOfThisAccountSyncs() = runTest {
        val (writer, _) = paired()
        writer.hikes.updateCustomName("hill", "Ridge")
        writer.remember(writer.receipts() + "\n" + damaged.first())

        writer.sync()

        assertThat(remote().hike?.customName).isEqualTo("Ridge")
        assertThat(writer.receipts().lines().last()).isEqualTo(damaged.first())
    }

    private suspend fun Phone.receipts() =
        checkNotNull(db.portable.hikeRevisionDao().get("hill")?.appliedRevision)

    private suspend fun Phone.remember(history: String) = db.portable.hikeRevisionDao().rememberSync("hill", history)

    private companion object {
        val damaged = listOf("token%writer=1", "token~deletion+local@writer=1")
    }
}
