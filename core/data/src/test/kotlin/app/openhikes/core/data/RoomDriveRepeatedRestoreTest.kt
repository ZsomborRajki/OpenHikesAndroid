package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.model.DriveAccount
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

/** A hike is restored on one phone while another has already brought it back to Drive. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveRepeatedRestoreTest : RoomDriveDerivedFixture() {
    private val cut = trail.copy(
        distanceMeters = 200.0,
        route = trail.route.take(2),
        originalRoute = trail.route,
        rawRoutePointCount = 0
    )

    @Test
    fun bothPhonesCanRestoreTheSameBackup() = runTest {
        for (renamesLast in listOf(true, false)) {
            files.records.clear()
            val (first, second) = deletedOnBoth()
            importBackup(first)
            importBackup(second)
            first.sync()
            val uploads = files.uploads
            second.sync()
            assertThat(files.uploads).isEqualTo(uploads)
            val (editor, reader) = if (renamesLast) second to first else first to second
            editor.hikes.updateCustomName("hill", "Ridge")
            editor.sync()
            reader.sync()
            assertSettled(first, second, name = "Ridge")
        }
    }

    @Test
    fun aRenameThatBroughtTheHikeBackSurvivesTheRestore() = runTest {
        for (loseCheckpoint in listOf(false, true)) {
            files.records.clear()
            val (restored, renamed) = renamedThenRestored()
            if (loseCheckpoint) restored.loseCheckpoints()
            restored.sync()
            assertSettled(restored, renamed, name = "Ridge")
            restored.hikes.updateCustomName("hill", "Summit")
            restored.sync()
            renamed.sync()
            assertSettled(restored, renamed, name = "Summit")
        }
    }

    @Test
    fun aTrimThatBroughtTheHikeBackSurvivesTheRestore() = runTest {
        val (restored, trimmed) = deletedWhile { it.trim(cut) }
        importBackup(restored)
        restored.walks.insert(walk("evening"))
        trimmed.sync()
        restored.sync()
        trimmed.sync()
        assertThat(restored.read()?.route).isEqualTo(cut.route)
        assertThat(restored.read()?.walks?.map { it.id }).containsExactly("outing", "evening")
        assertThat(trimmed.read()).isEqualTo(restored.read())
    }

    @Test
    fun anEditOfTheRestoredCopyReachesTheOtherPhoneHoweverManyEditsItMade() = runTest {
        for (renames in 1..EDITS) {
            files.records.clear()
            val (first, second) = deletedOnBoth()
            importBackup(first)
            importBackup(second)
            first.sync()
            repeat(renames) {
                first.hikes.updateCustomName("hill", "Draft $it")
                first.sync()
            }
            first.hikes.updateCustomName("hill", null)
            first.sync()
            second.hikes.updateCustomName("hill", "Ridge")
            second.walks.insert(walk("evening-$renames"))
            second.sync()
            first.sync()
            assertSettled(first, second, name = "Ridge")
            assertThat(first.read()?.walks).hasSize(2)
        }
    }

    @Test
    fun twoDifferentNamesWaitUntilTheHikerAgreesWithOne() = runTest {
        val (restored, renamed) = renamedThenRestored()
        restored.hikes.updateCustomName("hill", "Summit")
        val before = files.records.toMap()
        repeat(2) { restored.expectRetry() }
        assertThat(files.records).isEqualTo(before)
        assertThat(restored.read()?.customName).isEqualTo("Summit")
        restored.hikes.updateCustomName("hill", "Ridge")
        restored.sync()
        assertSettled(restored, renamed, name = "Ridge")
    }

    @Test
    fun twoVersionsOfTheSamePlaceWait() = runTest {
        val (restored, _) = renamedThenRestored()
        val edited = ArchivedPlace("spring", 43.2, 17.3, name = "Dry spring")
        restored.hikes.deleteHikeById("hill")
        importBackup(restored, archive = trail.copy(places = listOf(edited)))
        val before = files.records.toMap()
        restored.expectRetry()
        assertThat(files.records).isEqualTo(before)
        assertThat(restored.read()?.places?.single()?.name).isEqualTo("Dry spring")
    }

    @Test
    fun aFailedUploadBesideTheOtherVersionIsRepeated() = runTest {
        for (landed in listOf(false, true)) {
            for (loseCheckpoint in listOf(false, true)) {
                files.records.clear()
                val (restored, renamed) = renamedThenRestored()
                restored.walks.insert(walk("evening-$landed-$loseCheckpoint"))
                val fail: suspend () -> Unit = { throw IOException("No connection") }
                if (landed) files.afterCreate = { fail() } else files.beforeCreate = fail
                restored.expectRetry()
                files.beforeCreate = {}
                files.afterCreate = {}
                if (loseCheckpoint) restored.loseCheckpoints()
                restored.sync()
                renamed.sync()
                assertWithMessage("$landed $loseCheckpoint").that(restored.read()?.walks).hasSize(2)
                assertSettled(restored, renamed, name = "Ridge")
            }
        }
    }

    @Test
    fun deletingTheCopyAgainAfterAFailedUploadLeavesTheOtherPhonesEdit() = runTest {
        val (restored, renamed) = renamedThenRestored()
        restored.walks.insert(walk("evening"))
        files.beforeCreate = { throw IOException("No connection") }
        restored.expectRetry()
        files.beforeCreate = {}
        restored.hikes.deleteHikeById("hill")
        restored.sync()
        assertSettled(restored, renamed, name = "Ridge")
    }

    @Test
    fun aRestoreBetweenTwoSyncsOutlivesAnotherPhonesDeletion() = runTest {
        for (peerFirst in listOf(true, false)) {
            for (loseCheckpoint in listOf(false, true)) {
                for (open in listOf(false, true)) {
                    files.wipe()
                    val (phone, peer) = paired()
                    val backup = checkNotNull(phone.read())
                    if (peerFirst) peer.deleteAndSync()
                    phone.hikes.deleteHikeById("hill")
                    importBackup(phone, archive = backup)
                    if (!peerFirst) peer.deleteAndSync()
                    if (open) phone.storeBreakdowns(1, this)
                    if (loseCheckpoint) phone.loseCheckpoints()
                    val restored = phone.read()
                    phone.sync()
                    assertWithMessage("$peerFirst $loseCheckpoint $open").that(phone.read()).isEqualTo(restored)
                    assertThat(remote().hike).isEqualTo(restored)
                    peer.sync()
                    assertSettled(phone, peer, name = null)
                }
            }
        }
    }

    /** The other phone deletes the hike offline and only syncs after the restore was sent. */
    @Test
    fun aDeletionThatNeverSawTheSentRestoreLosesToo() = runTest {
        val (phone, peer) = paired()
        deleteAndRestore(phone)
        phone.sync()
        peer.hikes.deleteHikeById("hill")
        peer.sync()
        phone.sync()
        assertSettled(phone, peer, name = null)
    }

    @Test
    fun aRestoreWhoseUploadFailedStillOutlivesTheDeletion() = runTest {
        for (landed in listOf(false, true)) {
            for (loseCheckpoint in listOf(false, true)) {
                for (deletedBefore in listOf(false, true)) {
                    files.wipe()
                    val (phone, peer) = paired()
                    if (deletedBefore) peer.deleteAndSync()
                    deleteAndRestore(phone)
                    phone.failUpload(landed)
                    if (!deletedBefore && !landed) peer.deleteAndSync()
                    if (loseCheckpoint) phone.loseCheckpoints()
                    phone.sync()
                    peer.sync()
                    assertWithMessage("$landed $loseCheckpoint $deletedBefore").that(phone.read()).isNotNull()
                    assertSettled(phone, peer, name = null)
                }
            }
        }
    }

    /** Whatever the restore left behind must not outlive its sync, or no phone could delete the hike again. */
    @Test
    fun aDeletionThatSawTheRestoreWins() = runTest {
        for (landed in listOf(true, false)) {
            for (open in listOf(true, false)) {
                files.wipe()
                val (phone, peer) = paired()
                deleteAndRestore(phone)
                if (landed) phone.failUpload(landed = true) else phone.sync()
                peer.sync()
                if (open) phone.storeBreakdowns(1, this)
                peer.deleteAndSync()
                phone.sync()
                peer.sync()
                assertWithMessage("$landed $open").that(phone.read()).isNull()
                assertThat(remote().hike).isNull()
            }
        }
    }

    @Test
    fun onlyPuttingADeletedHikeBackCountsAsARestore() = runTest {
        for (open in listOf(true, false)) {
            files.wipe()
            val (phone, peer) = paired()
            peer.deleteAndSync()
            if (open) phone.storeBreakdowns(1, this)
            assertThat(importBackup(phone).restoredHikeCount).isEqualTo(0)
            phone.sync()
            assertThat(phone.read()).isNull()
            assertThat(remote().hike).isNull()
        }
    }

    @Test
    fun aRenameSurvivesARestoreBetweenTwoSyncs() = runTest {
        for (loseCheckpoint in listOf(false, true)) {
            files.wipe()
            val (phone, peer) = paired()
            peer.hikes.updateCustomName("hill", "Ridge")
            peer.sync()
            deleteAndRestore(phone)
            if (loseCheckpoint) phone.loseCheckpoints()
            phone.sync()
            peer.sync()
            assertSettled(phone, peer, name = "Ridge")
        }
    }

    @Test
    fun aRestoreCountsForEachAccountUntilThatAccountSynced() = runTest {
        val other = DriveConnection(DriveAccount("other", "other@example.org"), "other-writer")
        val (phone, peer) = paired()
        val records = files.records.toMap()
        files.records.clear()
        phone.sync(other)
        deleteAndRestore(phone)
        phone.sync(other)
        assertThat(remote().version.clock.values).containsExactly(2L)
        assertThat(phone.receipts()).hasSize(3)
        files.records.clear()
        files.records.putAll(records)
        peer.deleteAndSync()
        phone.sync()
        peer.sync()
        assertSettled(phone, peer, name = null)
        assertThat(phone.receipts()).hasSize(2)
    }

    /** What 0.1.3 reads: its first line names the latest receipt, and it skips any line without four fields. */
    @Test
    fun theReceiptsOfARestoreStayReadableForOlderBuilds() = runTest {
        val (phone, _) = paired()
        val before = phone.receipts()
        repeat(2) { deleteAndRestore(phone) }
        val after = phone.receipts()
        assertThat(after.dropLast(1)).isEqualTo(before)
        assertThat(after.last().split(':')).hasSize(2)
        assertThat(after.last()).doesNotContainMatch("[~%.!#^]")
        phone.sync()
        assertThat(phone.receipts()).hasSize(1)
    }

    private suspend fun Phone.receipts() =
        checkNotNull(db.portable.hikeRevisionDao().get("hill")?.appliedRevision).lines()

    private suspend fun Phone.deleteAndSync() {
        hikes.deleteHikeById("hill")
        sync()
    }

    private suspend fun TestScope.deleteAndRestore(phone: Phone) {
        val backup = checkNotNull(phone.read())
        phone.hikes.deleteHikeById("hill")
        assertThat(importBackup(phone, archive = backup).restoredHikeCount).isEqualTo(1)
    }

    private suspend fun Phone.failUpload(landed: Boolean) {
        val fail: suspend () -> Unit = { throw IOException("No connection") }
        if (landed) files.afterCreate = { fail() } else files.beforeCreate = fail
        expectRetry()
        files.beforeCreate = {}
        files.afterCreate = {}
    }

    private suspend fun assertSettled(first: Phone, second: Phone, name: String?) {
        val uploads = files.uploads
        first.sync()
        second.sync()
        first.sync()
        assertThat(first.read()?.customName).isEqualTo(name)
        assertThat(second.read()).isEqualTo(first.read())
        assertThat(remote().hike).isEqualTo(first.read())
        assertThat(files.uploads).isAtMost(uploads + 1)
    }

    private suspend fun TestScope.deletedOnBoth(): Pair<Phone, Phone> {
        val (first, second) = paired()
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.sync()
        assertThat(second.read()).isNull()
        return first to second
    }

    /** The second phone made [edit] before it saw the deletion, and has not synced since. */
    private suspend fun TestScope.deletedWhile(edit: suspend (Phone) -> Unit): Pair<Phone, Phone> {
        val (first, second) = paired()
        edit(second)
        first.hikes.deleteHikeById("hill")
        first.sync()
        return first to second
    }

    private suspend fun TestScope.renamedThenRestored(): Pair<Phone, Phone> {
        val (restored, renamed) = deletedWhile { it.hikes.updateCustomName("hill", "Ridge") }
        importBackup(restored)
        renamed.sync()
        assertThat(remote().hike?.customName).isEqualTo("Ridge")
        return restored to renamed
    }

    private companion object {
        const val EDITS = 4
    }
}
