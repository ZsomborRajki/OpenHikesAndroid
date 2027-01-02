package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.common.sync.HikePart
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import kotlinx.coroutines.test.TestScope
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

    @Test
    fun aRestoreOutlivesTheValuesAnOlderPhoneBroughtTheHikeBackWith() = runTest {
        for (newPhone in listOf(false, true)) {
            files.records.clear()
            val (deleting, _) = deletedWhileMeasured()
            val joined = DriveHike.merge(files.records.values.map { codec.decode("hill", it) })
            val measured = checkNotNull(joined.hike)
            files.records.clear()
            files.records[DriveFile("joined", "hill")] = codec.encode(joined)
            val restoring = if (newPhone) phone() else deleting
            importBackup(restoring, archive = if (newPhone) measured else flat)
            restoring.sync()
            assertWithMessage("$newPhone").that(restoring.read()).isNotNull()
            assertThat(remote().hike).isEqualTo(restoring.read())
            restoring.hikes.deleteHikeById("hill")
        }
    }

    @Test
    fun aRestoreSucceedsTheSameDeletionPublishedAgainByAnotherPhone() = runTest {
        for (failedBefore in listOf(false, true)) {
            files.records.clear()
            val (deleting, measuring) = deletedWhileMeasured()
            importBackup(deleting, archive = flat)
            if (failedBefore) {
                val complete = files.records.toMap()
                files.records.keys.retainAll { codec.decode("hill", complete.getValue(it)).hike == null }
                files.beforeCreate = { throw IOException("No connection") }
                deleting.expectRetry()
                files.beforeCreate = {}
                files.records.putAll(complete)
            }
            measuring.sync()
            assertThat(remote().hike).isNull()
            deleting.sync()
            measuring.sync()
            assertWithMessage("$failedBefore").that(remote().hike).isNotNull()
            assertThat(deleting.read()).isEqualTo(remote().hike)
            assertThat(measuring.read()).isEqualTo(remote().hike)
            for (phone in listOf(deleting, measuring)) phone.hikes.deleteHikeById("hill")
        }
    }

    /** One phone published the values it worked out between the listing and the upload of the other's deletion. */
    private suspend fun TestScope.deletedWhileMeasured(): Pair<Phone, Phone> {
        val (deleting, measuring) = pairedWithoutHeights()
        val before = files.records.toMap()
        measuring.storeBreakdowns(4, this)
        measuring.sync()
        val measured = files.records.toMap()
        files.records.clear()
        files.records.putAll(before)
        deleting.hikes.deleteHikeById("hill")
        deleting.sync()
        files.records.putAll(measured)
        return deleting to measuring
    }
}
