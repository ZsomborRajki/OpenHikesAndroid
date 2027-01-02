package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveStorageFullException
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The hiker's Google account has no storage left. Drive refuses uploads and still answers reads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveStorageFullTest : RoomDriveRestoreFixture() {
    @Test
    fun hikesFromAnotherPhoneArriveAfterASingleRefusedUpload() = runTest {
        val (phone, _) = withHikesOnBothSides()
        files.room = 0
        phone.expectStorageFull()
        assertThat(phone.ids()).containsExactly("ash", "birch", "cedar", "lake", "peak")
        assertThat(files.refusals).isEqualTo(1)
        assertThat(files.records.keys.map { it.hikeId }).containsExactly("lake", "peak")
        phone.expectStorageFull()
        assertThat(files.refusals).isEqualTo(2)
    }

    @Test
    fun aHikeThatNeverFitsDoesNotHoldBackSmallerOnes() = runTest {
        val phone = phone()
        val route = List(1_000) { trail.route[0].copy(latitude = 43 + it / 7_919.0, timestampEpochMillis = 1000L * it) }
        phone.seed(hike("a-long-one").copy(route = route))
        for (id in listOf("birch", "cedar")) phone.seed(hike(id))
        files.room = 3_000
        repeat(2) { phone.expectStorageFull() }
        assertThat(files.refusals).isEqualTo(2)
        assertThat(files.records.keys.map { it.hikeId }).containsExactly("birch", "cedar")
        phone.hikes.updateCustomName("cedar", "Cedar Hill")
        phone.expectStorageFull()
        assertThat(phone.ids()).containsExactly("a-long-one", "birch", "cedar")
        files.room = Int.MAX_VALUE
        val peer = phone()
        phone.sync()
        peer.sync()
        assertThat(peer.ids()).containsExactly("a-long-one", "birch", "cedar")
        assertThat(peer.hikes.getHikeById("cedar")?.customName).isEqualTo("Cedar Hill")
    }

    @Test
    fun aDriveThatFillsUpAmongManyHikesKeepsEveryRecordTrue() = runTest {
        val (phone, peer) = withHikesOnBothSides()
        phone.sync()
        peer.sync()
        val edited = (100 until 150).map { "hike-$it" }
        for (id in edited) phone.seed(hike(id))
        phone.sync()
        for (id in edited) phone.hikes.updateCustomName(id, "New $id")
        phone.hikes.deleteHikeById("ash")
        peer.seed(hike("willow"))
        peer.sync()
        val before = files.uploads
        files.beforeCreate = { if (files.uploads == before + FITTING) files.room = 0 }
        phone.expectStorageFull()
        assertThat(files.uploads).isEqualTo(before + FITTING)
        assertThat(files.refusals).isLessThan(edited.size / 2)
        assertThat(phone.ids()).containsAtLeastElementsIn(edited + "willow")
        // Each hike has exactly one file: the new one where it fitted, else the old one.
        assertThat(files.records.keys.map { it.hikeId }).containsNoDuplicates()
        assertThat(files.records.keys.map { it.hikeId }).containsAtLeastElementsIn(edited)
        files.beforeCreate = {}
        files.room = Int.MAX_VALUE
        phone.sync()
        peer.sync()
        assertThat(files.uploads).isEqualTo(before + edited.size + 1)
        assertThat(peer.ids()).containsExactlyElementsIn(edited + listOf("birch", "cedar", "lake", "peak", "willow"))
        for (id in edited) assertThat(peer.hikes.getHikeById(id)?.customName).isEqualTo("New $id")
    }

    @Test
    fun everyHikeHeldBackGoesOutOnceThereIsRoom() = runTest {
        val (phone, peer) = withHikesOnBothSides()
        files.room = 0
        repeat(2) { phone.expectStorageFull() }
        phone.hikes.updateCustomName("ash", "Ash Hill")
        files.room = Int.MAX_VALUE
        phone.sync()
        peer.sync()
        assertThat(peer.ids()).containsExactly("ash", "birch", "cedar", "lake", "peak")
        assertThat(peer.hikes.getHikeById("ash")?.customName).isEqualTo("Ash Hill")
        val uploads = files.uploads
        phone.sync()
        assertThat(files.uploads).isEqualTo(uploads)
    }

    @Test
    fun aHikeChangedOnBothSidesWaitsUnchangedAndThenKeepsBothChanges() = runTest {
        val (phone, peer) = paired()
        peer.hikes.updateCustomName("hill", "Ridge")
        peer.sync()
        phone.walks.insert(walk("evening"))
        val local = phone.read()
        val stored = files.records.toMap()
        val removals = files.removals.size
        files.room = 0
        repeat(3) { phone.expectStorageFull() }
        assertThat(phone.read()).isEqualTo(local)
        assertThat(files.records).isEqualTo(stored)
        assertThat(files.removals).hasSize(removals)
        files.room = Int.MAX_VALUE
        phone.sync()
        peer.sync()
        assertThat(phone.read()).isEqualTo(peer.read())
        assertThat(peer.read()?.customName).isEqualTo("Ridge")
        assertThat(peer.read()?.walks?.map { it.id }).containsExactly("outing", "evening")
    }

    @Test
    fun aDeletionThatStillFitsGoesOutAndFreesItsHikesFile() = runTest {
        val (phone, peer) = withHikesOnBothSides()
        phone.sync()
        peer.sync()
        phone.hikes.updateCustomName("ash", "Ash Hill")
        phone.hikes.deleteHikeById("peak")
        val old = files.records.keys.single { it.hikeId == "peak" }
        files.room = files.records.values.minOf { it.size } - 1
        phone.expectStorageFull()
        assertThat(files.refusals).isEqualTo(1)
        assertThat(files.removals).contains(old)
        peer.sync()
        assertThat(peer.ids()).containsExactly("ash", "birch", "cedar", "lake")
    }

    @Test
    fun refusedDeletionsAreTriedOnceAndKeepTheHikesFilesUntilTheyArrive() = runTest {
        val (phone, peer) = withHikesOnBothSides()
        phone.sync()
        peer.sync()
        phone.hikes.updateCustomName("birch", "Birch Hill")
        for (id in listOf("ash", "lake", "peak")) phone.hikes.deleteHikeById(id)
        val stored = files.records.toMap()
        val removals = files.removals.size
        files.room = 0
        phone.expectStorageFull()
        assertThat(files.refusals).isAtMost(2)
        assertThat(files.records).isEqualTo(stored)
        assertThat(files.removals).hasSize(removals)
        peer.sync()
        assertThat(peer.ids()).hasSize(5)
        files.room = Int.MAX_VALUE
        phone.sync()
        peer.sync()
        assertThat(phone.ids()).containsExactly("birch", "cedar")
        assertThat(peer.ids()).containsExactly("birch", "cedar")
    }

    /** The refusal undoes the record of the send, never what the hiker did while it ran. */
    @Test
    fun aChangeMadeDuringARefusedUploadIsNotUndone() = runTest {
        for (delete in listOf(true, false)) {
            files.wipe()
            val (phone, other) = paired()
            phone.hikes.updateCustomName("hill", "Ridge")
            files.room = 0
            files.beforeCreate = {
                files.beforeCreate = {}
                if (delete) phone.hikes.deleteHikeById("hill") else phone.hikes.updateCustomName("hill", "Cairn")
            }
            phone.expectStorageFull()
            files.room = Int.MAX_VALUE
            phone.sync()
            other.sync()
            assertWithMessage("$delete").that(other.read()?.customName).isEqualTo(if (delete) null else "Cairn")
            assertThat(other.read() == null).isEqualTo(delete)
            assertThat(other.read()).isEqualTo(phone.read())
            assertThat(files.records).hasSize(1)
        }
    }

    @Test
    fun manyRefusedPassesNeverLeaveAHikeStuck() = runTest {
        for (change in listOf("new", "edited", "deleted", "restored")) {
            files.records.clear()
            files.room = Int.MAX_VALUE
            val phone = phone()
            val peer = phone()
            phone.seed()
            if (change != "new") {
                phone.sync()
                peer.sync()
            }
            when (change) {
                "edited" -> phone.hikes.updateCustomName("hill", "Ridge")
                "deleted", "restored" -> phone.hikes.deleteHikeById("hill")
            }
            files.room = 0
            repeat(MANY) { phone.expectStorageFull() }
            if (change == "restored") {
                importBackup(phone)
                repeat(MANY) { phone.expectStorageFull() }
            }
            val local = phone.read()
            files.room = Int.MAX_VALUE
            phone.sync()
            peer.sync()
            assertWithMessage(change).that(remote().hike).isEqualTo(local)
            assertWithMessage(change).that(phone.read()).isEqualTo(local)
            assertWithMessage(change).that(peer.read()).isEqualTo(local)
        }
    }

    private suspend fun TestScope.withHikesOnBothSides(): Pair<Phone, Phone> {
        val peer = phone()
        for (id in listOf("lake", "peak")) peer.seed(hike(id))
        peer.sync()
        val phone = phone()
        for (id in listOf("ash", "birch", "cedar")) phone.seed(hike(id))
        return phone to peer
    }

    private fun hike(id: String) = trail.copy(id = id, places = emptyList(), walks = emptyList())

    private suspend fun Phone.ids() = hikes.getAllFinishedHikes().map { it.id }

    private suspend fun Phone.expectStorageFull() {
        assertThat(runCatching { sync() }.exceptionOrNull()).isInstanceOf(DriveStorageFullException::class.java)
    }

    private companion object {
        const val MANY = 12
        const val FITTING = 20
    }
}
