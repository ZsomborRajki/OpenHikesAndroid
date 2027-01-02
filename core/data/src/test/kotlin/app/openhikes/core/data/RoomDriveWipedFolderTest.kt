package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveStorageFullException
import app.openhikes.core.model.DriveConnection
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The hiker deleted OpenHikes's hidden data in Google Drive and then syncs again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveWipedFolderTest : RoomDriveRestoreFixture() {
    @Test
    fun aHikeTwoPhonesChangedAtOnceReturnsInOnePass() = runTest {
        for (reconnect in listOf(false, true)) {
            val (first, second) = merged()
            val joined = checkNotNull(first.read())
            files.wipe()
            if (reconnect) first.sync(DriveConnection(files.account, "new-connection")) else first.sync()
            assertThat(remote().hike).isEqualTo(joined)
            second.sync()
            assertSettled(first, second)
            assertThat(second.read()).isEqualTo(joined)
        }
    }

    @Test
    fun phonesThatBothSawTheEmptyFolderAgreeOnTheMergedHike() = runTest {
        val (first, second) = merged()
        files.wipe()
        files.beforeCreate = {
            files.beforeCreate = {}
            second.sync()
        }
        first.sync()
        assertSettled(first, second)
        assertThat(remote().hike?.customName).isEqualTo("Ridge")
        assertThat(remote().hike?.walks).hasSize(2)
    }

    @Test
    fun anEditOfTheMergedHikeReachesBothPhonesInEitherOrder() = runTest {
        for (editorFirst in listOf(true, false)) {
            val (first, second) = merged()
            files.wipe()
            second.places.deleteById("hill", "spring")
            if (editorFirst) second.sync()
            first.sync()
            second.sync()
            assertSettled(first, second)
            assertThat(first.read()?.places).isEmpty()
            assertThat(first.read()?.customName).isEqualTo("Ridge")
        }
    }

    @Test
    fun theMergedHikeStaysDeletedWhicheverPhoneSyncsFirst() = runTest {
        for (seenByDrive in listOf(true, false)) {
            for (deleterFirst in listOf(true, false)) {
                val (first, second) = merged()
                first.hikes.deleteHikeById("hill")
                if (seenByDrive) first.sync()
                files.wipe()
                if (deleterFirst) first.sync()
                second.sync()
                first.sync()
                assertSettled(first, second)
                assertWithMessage("$seenByDrive $deleterFirst").that(second.read()).isNull()
            }
        }
    }

    @Test
    fun aRestoredHikeReturnsInOnePass() = runTest {
        for (restoreFirst in listOf(true, false)) {
            files.wipe()
            val (first, second) = paired()
            first.hikes.deleteHikeById("hill")
            first.sync()
            if (restoreFirst) importBackup(first)
            files.wipe()
            if (!restoreFirst) importBackup(first)
            first.sync()
            assertThat(remote().hike).isEqualTo(first.read())
            second.sync()
            assertSettled(first, second)
            assertThat(second.read()).isNotNull()
        }
    }

    @Test
    fun aHikeRestoredWhileAnotherPhoneStillHeldItReturns() = runTest {
        for (rename in listOf(false, true)) {
            files.wipe()
            val (first, second) = paired()
            first.hikes.deleteHikeById("hill")
            first.sync()
            files.wipe()
            importBackup(first)
            first.walks.insert(walk("evening-$rename"))
            if (rename) second.hikes.updateCustomName("hill", "Ridge")
            second.sync()
            first.trySync()
            second.trySync()
            first.sync()
            second.sync()
            assertSettled(first, second)
            assertThat(first.read()?.walks).hasSize(2)
            if (rename) assertThat(first.read()?.customName).isEqualTo("Ridge")
        }
    }

    @Test
    fun aPhoneThatNeverHeldADeletedHikeStillRemembersItsDeletion() = runTest {
        for (witnessFirst in listOf(true, false)) {
            val (witness, holder) = witnessAndHolder()
            files.wipe()
            if (witnessFirst) witness.sync()
            holder.sync()
            witness.sync()
            assertSettled(witness, holder)
            assertWithMessage("$witnessFirst").that(holder.read()).isNull()
        }
    }

    @Test
    fun aCopyKeptForItsPhotosStaysOnThisPhoneAlone() = runTest {
        val (first, second) = paired()
        second.photos.insert(photo())
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.sync()
        files.wipe()
        second.sync()
        first.sync()
        assertThat(remote().hike).isNull()
        assertThat(second.read()).isNotNull()
        assertThat(first.read()).isNull()
    }

    @Test
    fun anEmptyListingAloneChangesNothing() = runTest {
        val (first, _) = merged()
        files.records.clear()
        assertThat(first.trySync()).isFalse()
        assertThat(files.records).isEmpty()

        files.wipe()
        val (restored, _) = paired()
        restored.hikes.deleteHikeById("hill")
        restored.sync()
        importBackup(restored)
        files.records.clear()
        assertThat(restored.trySync()).isFalse()
        assertThat(files.records).isEmpty()

        val (witness, _) = witnessAndHolder()
        files.records.clear()
        witness.sync()
        assertThat(files.records).isEmpty()
    }

    @Test
    fun aFailedReadOfTheOldFileChangesNothing() = runTest {
        val (first, _) = merged()
        files.wipe()
        files.beforeRead = { throw IOException("Drive request failed (403)") }
        assertThat(first.trySync()).isFalse()
        assertThat(files.records).isEmpty()
        files.beforeRead = {}
        first.sync()
        assertThat(remote().hike).isEqualTo(first.read())
    }

    /** The old file is gone because of a newer deletion, which the first listing did not show yet. */
    @Test
    fun aNewerDeletionThatTurnsUpAfterwardsStillHoldsTheRestoreBack() = runTest {
        val (first, second) = paired()
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.sync()
        importBackup(first)
        importBackup(second)
        second.sync()
        second.hikes.deleteHikeById("hill")
        second.sync()
        val newer = files.records.toMap()
        files.records.clear()
        files.afterCreate = {
            files.afterCreate = {}
            files.records.putAll(newer)
        }
        assertThat(first.trySync()).isFalse()
        second.sync()
        assertThat(remote().hike).isNull()
        assertThat(second.read()).isNull()
    }

    @Test
    fun aLostReplyOrAFailedUploadIsMadeUpForByTheNextPass() = runTest {
        for (landed in listOf(true, false)) {
            for (upload in 1..2) {
                files.wipe()
                val (first, second) = paired()
                first.hikes.deleteHikeById("hill")
                first.sync()
                importBackup(first)
                files.wipe()
                first.loseUpload(landed, upload)
                first.sync()
                second.sync()
                assertSettled(first, second)
                assertWithMessage("$landed $upload").that(second.read()).isNotNull()
            }
            val (first, second) = merged()
            files.wipe()
            first.loseUpload(landed)
            second.sync()
            first.sync()
            assertSettled(first, second)
            assertThat(first.read()?.walks).hasSize(2)
        }
    }

    @Test
    fun aFullDriveHoldsTheMergedHikeBackUntilThereIsRoom() = runTest {
        val (first, second) = merged()
        val joined = first.read()
        files.wipe()
        files.room = 0
        repeat(2) { first.expectStorageFull() }
        assertThat(files.refusals).isEqualTo(2)
        assertThat(first.read()).isEqualTo(joined)
        files.room = Int.MAX_VALUE
        first.sync()
        second.sync()
        assertSettled(first, second)
        assertThat(second.read()).isEqualTo(joined)
    }

    @Test
    fun aRestoreAFullDriveRefusedReturnsAfterTheHiddenDataIsDeleted() = runTest {
        for (rename in listOf(true, false)) {
            for (holderFirst in listOf(true, false)) {
                files.wipe()
                val (phone, holder) = restoreRefused()
                files.wipe()
                if (rename) phone.hikes.updateCustomName("hill", "Ridge")
                val restored = phone.read()
                // This one never saw the deletion, nor the restore.
                if (holderFirst) holder.sync()
                phone.sync()
                assertWithMessage("$rename $holderFirst").that(phone.read()).isEqualTo(restored)
                assertThat(remote().hike).isEqualTo(restored)
                holder.sync()
                assertSettled(phone, holder)
            }
        }
    }

    @Test
    fun aRefusedRestoreCanBeDeletedAndRestoredAgain() = runTest {
        for (syncFull in listOf(true, false)) {
            for (restore in listOf(true, false)) {
                files.wipe()
                val (phone, holder) = restoreRefused()
                phone.hikes.deleteHikeById("hill")
                if (syncFull) {
                    // Drive already holds this deletion, so there is nothing to send.
                    files.room = 0
                    phone.sync()
                    files.room = Int.MAX_VALUE
                }
                files.wipe()
                if (restore) importBackup(phone)
                phone.sync()
                holder.sync()
                assertSettled(phone, holder)
                assertWithMessage("$syncFull $restore").that(holder.read() != null).isEqualTo(restore)
            }
        }
    }

    /** The refusal says nothing about an earlier send, which may have arrived. */
    @Test
    fun aRefusalDoesNotForgetAnEarlierSendWithoutAReply() = runTest {
        val (phone, holder) = paired()
        phone.hikes.deleteHikeById("hill")
        phone.sync()
        importBackup(phone)
        val deletion = files.records.toMap()
        phone.loseUpload(landed = true)
        val landed = files.records.toMap()
        files.records.clear()
        files.records.putAll(deletion)
        phone.hikes.updateCustomName("hill", "Ridge")
        files.room = 0
        phone.expectStorageFull()
        files.room = Int.MAX_VALUE
        files.records.putAll(landed)
        holder.sync()
        holder.places.deleteById("hill", "spring")
        holder.sync()
        phone.sync()
        holder.sync()
        assertSettled(phone, holder)
        assertThat(holder.read()?.customName).isEqualTo("Ridge")
        assertThat(holder.read()?.places).isEmpty()
    }

    @Test
    fun anEmptyListingAloneDoesNotSettleARefusedRestore() = runTest {
        val (phone, _) = restoreRefused()
        val deletion = files.records.toMap()
        files.records.clear()
        repeat(2) { assertThat(phone.trySync()).isFalse() }
        assertThat(files.records).isEmpty()
        files.records.putAll(deletion)
        phone.sync()
        assertThat(remote().hike).isEqualTo(phone.read())
    }

    /** One phone restored a synced deletion that the other never saw, and Drive had no room for it. */
    private suspend fun TestScope.restoreRefused(): Pair<Phone, Phone> {
        val (phone, holder) = paired()
        phone.hikes.deleteHikeById("hill")
        phone.sync()
        importBackup(phone)
        files.room = 0
        phone.expectStorageFull()
        files.room = Int.MAX_VALUE
        return phone to holder
    }

    /** What goes back is an upload like any other: once one is refused, none as large is tried. */
    @Test
    fun aFullDriveIsNotAskedForEveryHikeThatGoesBack() = runTest {
        val phone = phone()
        val hikes = List(MANY) { trail.copy(id = "hike-$it", places = emptyList(), walks = emptyList()) }
        for (hike in hikes) phone.seed(hike)
        phone.sync()
        for (hike in hikes) phone.hikes.deleteHikeById(hike.id)
        phone.sync()
        for (hike in hikes) importBackup(phone, archive = hike)
        files.wipe()
        files.room = 0
        phone.expectStorageFull()
        assertThat(files.refusals).isLessThan(MANY / 2)
        files.room = Int.MAX_VALUE
        phone.sync()
        assertThat(files.records.map { (file, bytes) -> codec.decode(file.hikeId, bytes).hike?.id })
            .containsExactlyElementsIn(hikes.map { it.id })
    }

    @Test
    fun theOtherAccountKeepsItsHistory() = runTest {
        val (first, _) = merged()
        val checkpoints = first.db.local.driveCheckpointDao()
        val kept = checkpoints.forAccount(files.account.id)
        val other = DriveConnection(files.account.copy(id = "other"), "other-writer")
        files.wipe()
        first.sync(other)
        files.wipe()
        first.sync(other)
        assertThat(files.records).hasSize(1)
        assertThat(checkpoints.forAccount(files.account.id)).isEqualTo(kept)
    }

    /** A rename on one phone and a walk on the other, joined on Drive and seen by both. */
    private suspend fun TestScope.merged(): Pair<Phone, Phone> {
        files.wipe()
        val (first, second) = paired()
        first.hikes.updateCustomName("hill", "Ridge")
        second.walks.insert(walk("evening-${files.uploads}"))
        files.beforeCreate = {
            files.beforeCreate = {}
            second.sync()
        }
        first.sync()
        first.sync()
        second.sync()
        assertThat(remote().version.branches).hasSize(2)
        return first to second
    }

    private suspend fun TestScope.witnessAndHolder(): Pair<Phone, Phone> {
        files.wipe()
        val (first, holder) = paired()
        first.hikes.deleteHikeById("hill")
        first.sync()
        return phone().also { it.sync() } to holder
    }

    private suspend fun Phone.loseUpload(landed: Boolean, upload: Int = 1) {
        var left = upload
        val fail = { if (--left == 0) throw IOException("No connection") }
        if (landed) files.afterCreate = { fail() } else files.beforeCreate = { fail() }
        assertThat(trySync()).isFalse()
        files.afterCreate = {}
        files.beforeCreate = {}
    }

    private suspend fun Phone.expectStorageFull() {
        assertThat(runCatching { sync() }.exceptionOrNull()).isInstanceOf(DriveStorageFullException::class.java)
    }

    private suspend fun Phone.trySync(): Boolean = try {
        sync()
        true
    } catch (_: IOException) {
        false
    }

    /** Another pass on each phone has nothing left to send or read, and one file holds the hike. */
    private suspend fun assertSettled(first: Phone, second: Phone) {
        repeat(2) {
            first.sync()
            second.sync()
        }
        val uploads = files.uploads
        val reads = files.reads.size
        first.sync()
        second.sync()
        assertThat(files.uploads).isEqualTo(uploads)
        assertThat(files.reads).hasSize(reads)
        assertThat(files.records).hasSize(1)
        assertThat(first.read()).isEqualTo(second.read())
        assertThat(remote().hike).isEqualTo(first.read())
    }

    private companion object {
        const val MANY = 20
    }
}
