package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.sync.DriveHike
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Two phones show the same place, which a restore gave a second mark. Merging keeps it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDrivePlaceMarksTest : RoomDriveRestoreFixture() {
    @Test
    fun aPlaceBothVersionsHoldSurvivesTheirMerge() = runTest {
        for (renames in listOf(false, true)) {
            files.wipe()
            val (phone, peer) = apart(renames)
            peer.photos.insert(photo())
            assertThat(peer.photos.updatePlaceId("hill", "picture", "spring")).isEqualTo(1)
            peer.walks.insert(walk("evening-$renames"))
            peer.sync()
            phone.sync()
            assertWithMessage("$renames").that(peer.read()?.places).isEqualTo(trail.places)
            assertThat(peer.photos.getById("picture")?.placeId).isEqualTo("spring")
            assertSettled(phone, peer)
        }
    }

    @Test
    fun bothPhonesMergingAtOnceWriteTheSameVersion() = runTest {
        val (phone, peer) = apart()
        peer.walks.insert(walk("evening"))
        publishUnmerged(peer)
        files.beforeCreate = {
            files.beforeCreate = {}
            phone.sync()
        }
        peer.sync()
        val (first, second) = files.records.values.toList()
        assertThat(first).isEqualTo(second)
        phone.sync()
        assertThat(phone.read()?.places).isEqualTo(trail.places)
        assertSettled(phone, peer)
    }

    @Test
    fun aLostReplyToTheRepairRepeatsTheSameVersion() = runTest {
        // A phone that lost its checkpoint too waits for the version it edited, if nothing was sent.
        for ((landed, loseCheckpoint) in listOf(true to true, true to false, false to false)) {
            files.wipe()
            val (phone, peer) = apart()
            peer.walks.insert(walk("evening-$landed-$loseCheckpoint"))
            val fail: suspend () -> Unit = { throw IOException("No connection") }
            if (landed) files.afterCreate = { fail() } else files.beforeCreate = fail
            peer.expectRetry()
            files.beforeCreate = {}
            files.afterCreate = {}
            val sent = if (landed) files.records.values.last() else null
            if (loseCheckpoint) peer.loseCheckpoints()
            peer.sync()
            phone.sync()
            assertWithMessage("$landed $loseCheckpoint").that(peer.read()?.places).isEqualTo(trail.places)
            if (sent != null) assertThat(files.records.values.single()).isEqualTo(sent)
            assertSettled(phone, peer)
        }
    }

    @Test
    fun aPlaceRemovedOnOneSideStaysRemoved() = runTest {
        for (peerRemoves in listOf(true, false)) {
            files.wipe()
            val (phone, peer) = apart()
            if (peerRemoves) {
                peer.places.deleteById("hill", "spring")
            } else {
                phone.places.deleteById("hill", "spring")
                phone.sync()
            }
            peer.walks.insert(walk("evening-$peerRemoves"))
            peer.sync()
            phone.sync()
            assertWithMessage("$peerRemoves").that(phone.read()?.places).isEmpty()
            assertSettled(phone, peer)
        }
    }

    /** The third phone removes the place while the other two merge, and syncs last. */
    @Test
    fun aRemovalTheRepairNeverSawStillWins() = runTest {
        val (phone, peer) = apart()
        val third = phone()
        third.sync()
        assertThat(third.read()?.places).isEqualTo(trail.places)
        peer.walks.insert(walk("evening"))
        peer.sync()
        assertThat(remote().hike?.places).isEqualTo(trail.places)
        third.places.deleteById("hill", "spring")
        third.sync()
        phone.sync()
        peer.sync()
        assertThat(phone.read()?.places).isEmpty()
        assertThat(third.read()).isEqualTo(phone.read())
        assertSettled(phone, peer)
    }

    /** The peer removes the place, and the other phone restores the whole hike after seeing that. */
    @Test
    fun aRemovalMadeAfterARestoreStaysWhenTheRestoringPhoneGoesOn() = runTest {
        val (phone, peer) = apart()
        peer.places.deleteById("hill", "spring")
        peer.sync()
        phone.sync()
        assertThat(phone.read()?.places).isEmpty()
        val backup = checkNotNull(phone.read())
        phone.hikes.deleteHikeById("hill")
        importBackup(phone, archive = backup)
        peer.walks.insert(walk("evening"))
        phone.sync()
        peer.sync()
        phone.sync()
        assertThat(phone.read()?.places).isEmpty()
        assertSettled(phone, peer)
    }

    @Test
    fun aPlaceRenamedOnOneSideKeepsTheNewName() = runTest {
        val (phone, peer) = apart()
        val renamed = ArchivedPlace("spring", 43.2, 17.3, name = "Dry spring", note = "No water")
        phone.places.updateDetails("spring", "Dry spring", null, "No water")
        phone.sync()
        peer.walks.insert(walk("evening"))
        peer.sync()
        phone.sync()
        assertThat(phone.read()?.places).containsExactly(renamed)
        assertSettled(phone, peer)
    }

    /** The first phone holds the place under its old mark and the second under the restored one. */
    private suspend fun TestScope.apart(renames: Boolean = false): Pair<Phone, Phone> {
        val (phone, peer) = paired()
        phone.hikes.deleteHikeById("hill")
        phone.sync()
        importBackup(phone)
        phone.sync()
        if (renames) {
            peer.hikes.updateCustomName("hill", "Summit")
        } else {
            peer.walks.insert(walk("morning"))
        }
        peer.sync()
        phone.hikes.deleteHikeById("hill")
        phone.sync()
        phone.hikes.updateCustomName("hill", "Ridge")
        phone.sync()
        assertThat(phone.read()?.places).isEqualTo(trail.places)
        assertThat(peer.read()?.places).isEqualTo(trail.places)
        return phone to peer
    }

    /** Leaves [phone]'s own version beside the other one, as an upload before it read that one does. */
    private suspend fun publishUnmerged(phone: Phone) {
        val unread = files.records.toMap()
        files.records.clear()
        phone.sync()
        files.records.putAll(unread)
        assertThat(files.records).hasSize(2)
        assertThat(DriveHike.merge(files.records.values.map { codec.decode("hill", it) }).hike?.places).isEmpty()
    }

    private suspend fun assertSettled(first: Phone, second: Phone) {
        val uploads = files.uploads
        first.sync()
        second.sync()
        first.sync()
        assertThat(second.read()).isEqualTo(first.read())
        assertThat(remote().hike).isEqualTo(first.read())
        assertThat(files.uploads).isEqualTo(uploads)
    }
}
