package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.common.sync.HikePart
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One phone deletes a hike that another had only opened. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveDerivedDeletionTest : RoomDriveDerivedFixture() {
    @Test
    fun aHikeThatWasOnlyOpenedStaysDeletedInAnyOrderOfSyncs() = runTest {
        for ((seed, turns) in listOf("AB", "BA", "BBA").withIndex()) {
            files.records.clear()
            val (deleting, viewing) = pairedWithoutHeights()
            viewing.fillHeights(seed + 1, this)
            if (turns.startsWith("BB")) viewing.sync()
            viewing.storeBreakdowns(seed + 1, this)
            deleting.hikes.deleteHikeById("hill")
            val phones = mapOf('A' to deleting, 'B' to viewing)
            repeat(2) { for (turn in turns) phones.getValue(turn).sync() }
            assertWithMessage(turns).that(deleting.read()).isNull()
            assertWithMessage(turns).that(viewing.read()).isNull()
            assertThat(remote().hike).isNull()
            val uploads = files.uploads
            for (phone in phones.values) phone.sync()
            assertThat(files.uploads).isEqualTo(uploads)
        }
    }

    @Test
    fun anEditBesideTheValuesStillBringsTheHikeBack() = runTest {
        for (turns in listOf("AB", "BA")) {
            files.records.clear()
            val (deleting, editing) = pairedWithoutHeights()
            editing.storeBreakdowns(1, this)
            editing.walks.insert(walk("evening-$turns"))
            editing.fillHeights(1, this)
            deleting.hikes.deleteHikeById("hill")
            val edited = checkNotNull(editing.read())
            val phones = mapOf('A' to deleting, 'B' to editing)
            repeat(2) { for (turn in turns) phones.getValue(turn).sync() }
            assertThat(deleting.read()).isEqualTo(edited)
            assertThat(editing.read()).isEqualTo(edited)
            // The walk IDs are global. Leave none behind for the next order.
            for (phone in phones.values) phone.hikes.deleteHikeById("hill")
        }
    }

    @Test
    fun valuesAreNoReasonToWaitAfterThePhoneLosesItsCheckpoint() = runTest {
        val (deleting, viewing) = pairedWithoutHeights()
        viewing.storeBreakdowns(2, this)
        viewing.loseCheckpoints()
        deleting.hikes.deleteHikeById("hill")
        deleting.sync()
        viewing.sync()
        assertThat(viewing.read()).isNull()
        assertThat(remote().hike).isNull()
    }

    @Test
    fun openingACopyKeptForItsPhotosDoesNotPublishItAgain() = runTest {
        for (loseCheckpoint in listOf(false, true)) {
            files.records.clear()
            val (deleting, viewing) = pairedWithoutHeights()
            viewing.photos.insert(photo())
            deleting.hikes.deleteHikeById("hill")
            deleting.sync()
            viewing.sync()
            viewing.storeBreakdowns(3, this)
            if (loseCheckpoint) viewing.loseCheckpoints()
            val kept = checkNotNull(viewing.read())
            repeat(2) { viewing.sync() }
            assertThat(remote().hike).isNull()
            assertThat(viewing.read()).isEqualTo(kept)
            viewing.hikes.updateCustomName("hill", "Mine")
            viewing.sync()
            assertThat(remote().hike?.customName).isEqualTo("Mine")
        }
    }

    @Test
    fun aDeletionRetiresTheValuesAnOlderBuildPublishedButNotItsTrim() = runTest {
        for (trim in listOf(false, true)) {
            files.records.clear()
            val (deleting, _) = pairedWithoutHeights()
            val agreed = remote()
            val hike = checkNotNull(agreed.hike)
            val next = if (trim) hike.copy(route = hike.route.take(2)) else hike
            val write = DriveHike.changed(
                "hill",
                next.copy(surfaceMetersByCategory = mapOf("gravel" to 9.0)),
                agreed.version,
                "older"
            )
            val sent = if (trim) write.version else checkNotNull(write.version.asOtherWriter(agreed.version))
            val stamp = sent.parts.getValue(HikePart.TRAIL).copy(order = sent.clock.values.sum())
            files.records.clear()
            files.records[DriveFile("older", "hill")] =
                codec.encode(write.copy(version = sent.copy(parts = sent.parts + (HikePart.TRAIL to stamp))))
            deleting.hikes.deleteHikeById("hill")
            deleting.sync()
            assertThat(remote().hike).isEqualTo(if (trim) write.hike else null)
        }
    }
}
