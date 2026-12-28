package app.openhikes.core.data

import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveWalkReplacementTest : RoomDriveFixture() {
    @Test
    fun aMissedDeletionAndRestoreRemovesTheOldWalkEvenAfterARename() = runTest {
        val (first, second) = replacement()
        val uploads = files.uploads
        repeat(2) { second.sync() }
        assertThat(files.uploads).isEqualTo(uploads)
        assertThat(second.read()).isEqualTo(remote().hike)
        assertThat(second.walks.getByHikeId("hill").map { it.id }).containsExactly("outing")
        assertOutings(second, 2)

        second.hikes.updateCustomName("hill", "Ridge")
        second.sync()
        first.sync()
        assertThat(remote().hike?.customName).isEqualTo("Ridge")
        assertThat(remote().hike?.walks).isEqualTo(trail.walks)
        assertThat(first.read()).isEqualTo(remote().hike)
        assertThat(second.read()).isEqualTo(remote().hike)
        assertOutings(first, 2)
        assertOutings(second, 2)
    }

    @Test
    fun aWalkStartedDuringThePullDefersReplacementAndItsResultReachesBothPhones() = runTest {
        val (first, second) = replacement()
        files.afterRead = { second.active = true }
        second.expectRetry()
        files.afterRead = {}
        assertThat(second.walks.getById("extra")).isNotNull()
        second.walks.insert(walk("local"))
        second.active = false
        second.sync()
        first.sync()
        assertThat(remote().hike?.walks?.map { it.id }).containsExactly("outing", "extra", "local")
        assertThat(first.read()).isEqualTo(remote().hike)
        assertThat(second.read()).isEqualTo(remote().hike)
    }

    private suspend fun TestScope.replacement(): Pair<Phone, Phone> {
        val (first, second) = paired()
        first.walks.insert(walk("extra"))
        first.sync()
        second.sync()
        assertOutings(second, 3)
        first.hikes.deleteHikeById("hill")
        first.sync()
        first.seed()
        first.sync()
        assertThat(first.read()).isEqualTo(remote().hike)
        assertThat(remote().hike?.walks).isEqualTo(trail.walks)
        return first to second
    }

    private suspend fun TestScope.assertOutings(phone: Phone, expected: Int) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val (dir, store) = createTestPhotoStore(dispatcher)
        try {
            val library = createTestHikeRepository(
                ApplicationProvider.getApplicationContext(),
                phone.db.portable,
                phone.db.local,
                store,
                dispatcher
            )
            // The timed line counts once in addition to the walks along it.
            val history = library.computeLibraryHistory(10_000L, ZoneOffset.UTC).getOrThrow()
            val totals = library.computeLibraryTotals(10_000L, ZoneOffset.UTC).getOrThrow()
            assertThat(history.count).isEqualTo(expected)
            assertThat(totals.allTime.outings).isEqualTo(expected)
        } finally {
            dir.deleteRecursively()
        }
    }
}
