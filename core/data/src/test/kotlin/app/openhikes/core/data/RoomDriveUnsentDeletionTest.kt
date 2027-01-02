package app.openhikes.core.data

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The upload of a deletion failed before Drive got it, and then the hiker restored a backup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveUnsentDeletionTest : RoomDriveRestoreFixture() {
    private enum class Receipt { CURRENT, STORE_VERSION, CHECKPOINT_ONLY }

    @Test
    fun theRestoredHikeSyncsAgain() = runTest {
        for (receipt in Receipt.entries) {
            for (loseCheckpoint in listOf(false, true)) {
                // The oldest builds kept the attempt only in the checkpoint.
                if (receipt == Receipt.CHECKPOINT_ONLY && loseCheckpoint) continue
                for (rename in listOf(false, true)) {
                    files.records.clear()
                    val (phone, peer) = paired()
                    phone.deleteWithoutReachingDrive(receipt)
                    importBackup(phone)
                    if (rename) phone.hikes.updateCustomName("hill", "Ridge")
                    if (loseCheckpoint) phone.loseCheckpoints()
                    val restored = checkNotNull(phone.read())
                    phone.sync()
                    assertWithMessage("$receipt $loseCheckpoint $rename").that(remote().hike).isEqualTo(restored)
                    phone.assertSettledWith(peer)
                    assertThat(peer.read()).isEqualTo(restored)
                }
            }
        }
    }

    @Test
    fun anotherPhonesEditSurvivesTheRestore() = runTest {
        for (receipt in listOf(Receipt.CURRENT, Receipt.STORE_VERSION)) {
            files.records.clear()
            val (phone, peer) = paired()
            phone.deleteWithoutReachingDrive(receipt)
            peer.hikes.updateCustomName("hill", "Ridge")
            peer.sync()
            importBackup(phone)
            phone.walks.insert(walk("evening-$receipt"))
            phone.sync()
            phone.assertSettledWith(peer)
            assertThat(phone.read()?.customName).isEqualTo("Ridge")
            assertThat(peer.read()?.walks?.map { it.id }).containsExactly("outing", "evening-$receipt")
        }
    }

    @Test
    fun anEditThatWasThereBeforeTheFailedDeletionSurvivesTheRestore() = runTest {
        for (receipt in listOf(Receipt.CURRENT, Receipt.STORE_VERSION)) {
            files.records.clear()
            val (phone, peer) = paired()
            peer.hikes.updateCustomName("hill", "Ridge")
            peer.sync()
            phone.deleteWithoutReachingDrive(receipt)
            importBackup(phone)
            phone.sync()
            phone.assertSettledWith(peer)
            assertThat(phone.read()?.customName).isEqualTo("Ridge")
        }
    }

    @Test
    fun anEditThatFailedBeforeTheDeletionDoesNotHoldBackTheRestore() = runTest {
        for (receipt in listOf(Receipt.CURRENT, Receipt.STORE_VERSION)) {
            files.records.clear()
            val (phone, peer) = paired()
            phone.walks.insert(walk("unsent-$receipt"))
            phone.failToCreate()
            phone.deleteWithoutReachingDrive(receipt)
            importBackup(phone)
            phone.sync()
            phone.assertSettledWith(peer)
            assertThat(remote().hike).isNotNull()
        }
    }

    @Test
    fun aDeletionInterruptedBeforeItsCheckpointDoesNotHoldBackTheRestore() = runTest {
        val (phone, peer) = paired()
        phone.hikes.deleteHikeById("hill")
        phone.failCheckpoint(expected = null)
        peer.hikes.updateCustomName("hill", "Ridge")
        peer.sync()
        importBackup(phone)
        phone.sync()
        phone.assertSettledWith(peer)
        assertThat(phone.read()?.customName).isEqualTo("Ridge")
    }

    @Test
    fun aWalkAStaleListingHidesSurvivesTheRestore() = runTest {
        val (phone, peer) = paired()
        val original = files.records.toMap()
        phone.walks.insert(walk("arrived"))
        files.afterCreate = { throw IOException("Lost reply") }
        phone.expectRetry()
        files.afterCreate = {}
        peer.sync()
        peer.walks.insert(walk("unseen"))
        peer.sync()
        val complete = files.records.toMap()
        files.records.clear()
        files.records.putAll(original)
        phone.deleteWithoutReachingDrive(Receipt.CURRENT)
        importBackup(phone)
        phone.sync()
        files.records.putAll(complete)
        phone.sync()
        phone.assertSettledWith(peer)
        assertThat(phone.read()?.walks?.map { it.id }).contains("unseen")
    }

    @Test
    fun aRestoreWhoseOwnUploadFailsIsRepeated() = runTest {
        for (landed in listOf(false, true)) {
            for (loseCheckpoint in listOf(false, true)) {
                files.records.clear()
                val (phone, peer) = paired()
                phone.deleteWithoutReachingDrive(Receipt.CURRENT)
                importBackup(phone)
                val fail: suspend () -> Unit = { throw IOException("No connection") }
                if (landed) files.afterCreate = { fail() } else files.beforeCreate = fail
                phone.expectRetry()
                files.beforeCreate = {}
                files.afterCreate = {}
                if (loseCheckpoint) phone.loseCheckpoints()
                phone.sync()
                phone.assertSettledWith(peer)
                assertWithMessage("$landed $loseCheckpoint").that(remote().hike).isNotNull()
            }
        }
    }

    @Test
    fun aDeletionThatFailedTwiceIsKnownNotToHaveArrivedEitherTime() = runTest {
        val (phone, peer) = paired()
        phone.deleteWithoutReachingDrive(Receipt.CURRENT)
        phone.failToCreate()
        importBackup(phone)
        phone.sync()
        phone.assertSettledWith(peer)
        assertThat(remote().hike).isNotNull()
    }

    @Test
    fun aDeletionThatArrivedOnTheSecondOfTwoSendsStillHasToBeListed() = runTest {
        val (phone, _) = paired()
        val original = files.records.toMap()
        phone.deleteWithoutReachingDrive(Receipt.CURRENT)
        files.afterCreate = { throw IOException("Lost reply") }
        phone.expectRetry()
        files.afterCreate = {}
        importBackup(phone)
        val complete = files.records.toMap()
        files.records.keys.retainAll(original.keys)
        repeat(2) { phone.expectRetry() }
        assertThat(files.records).isEqualTo(original)
        files.records.putAll(complete)
        phone.sync()
        assertThat(remote().hike).isEqualTo(phone.read())
    }

    @Test
    fun oneRequestReservesTheFilesOfEveryDeletionInAPass() = runTest {
        val phone = phone()
        for (id in listOf("hill", "lake", "peak")) {
            phone.seed(trail.copy(id = id, places = emptyList(), walks = emptyList()))
        }
        phone.sync()
        assertThat(files.idRequests).isEqualTo(0)
        for (id in listOf("hill", "lake", "peak")) phone.hikes.deleteHikeById(id)
        phone.sync()
        assertThat(files.idRequests).isEqualTo(1)
        assertThat(files.records.keys.map { it.id }.filter { it.startsWith("reserved-") }).hasSize(3)
        phone.sync()
        assertThat(files.idRequests).isEqualTo(1)
    }

    private suspend fun Phone.deleteWithoutReachingDrive(receipt: Receipt) {
        hikes.deleteHikeById("hill")
        failToCreate()
        val revisions = db.portable.hikeRevisionDao()
        val current = checkNotNull(revisions.get("hill")?.appliedRevision)
        assertThat(current).contains("~")
        when (receipt) {
            Receipt.CURRENT -> Unit
            Receipt.STORE_VERSION -> revisions.rememberSync("hill", current.substringBefore("^"))
            Receipt.CHECKPOINT_ONLY -> revisions.rememberSync("hill", current.substringBefore("~"))
        }
    }

    private suspend fun Phone.failToCreate() {
        files.beforeCreate = { throw IOException("No connection") }
        expectRetry()
        files.beforeCreate = {}
    }

    private suspend fun Phone.assertSettledWith(peer: Phone) {
        peer.sync()
        sync()
        val uploads = files.uploads
        peer.sync()
        sync()
        assertThat(files.uploads).isEqualTo(uploads)
        assertThat(peer.read()).isEqualTo(read())
        assertThat(remote().hike).isEqualTo(read())
    }
}
