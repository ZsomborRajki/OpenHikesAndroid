package app.openhikes.core.data

import app.openhikes.core.model.DriveConnection
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveRecoveryTest : RoomDriveFixture() {
    @Test
    fun aSurvivingReceiptCannotAgreeWithAnOlderListingAfterCheckpointLoss() = runTest {
        val first = phone()
        first.seed()
        first.sync()
        val stale = files.records.toMap()
        first.places.deleteById("hill", "spring")
        first.sync()
        val latest = files.records.toMap()
        first.loseCheckpoints()
        val revisions = first.db.portable.hikeRevisionDao()
        val receipt = checkNotNull(revisions.get("hill")?.appliedRevision)
        files.records.clear()
        first.expectRetry()
        files.records.putAll(stale)
        first.expectRetry()
        assertThat(first.places.getById("spring")).isNull()
        assertThat(revisions.get("hill")?.appliedRevision).isEqualTo(receipt)
        assertThat(files.records).isEqualTo(stale)

        // Older phones recorded only the content and version digests.
        revisions.rememberSync("hill", receipt.substringBefore('|') + ":" + receipt.substringAfterLast(':'))
        first.expectRetry()
        files.records.putAll(latest)
        repeat(2) { first.sync() }
        assertThat(files.records).isEqualTo(latest)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun losingTheFirstUploadReplyAndCheckpointsCannotBringBackARemovedPlace() = runTest {
        val first = phone()
        val second = phone()
        first.seed()
        files.afterCreate = { throw IOException("First reply lost") }
        first.expectRetry()
        files.afterCreate = {}
        second.sync()
        second.places.deleteById("hill", "spring")
        second.sync()
        val cloud = remote()
        assertThat(cloud.hike?.places).isEmpty()
        first.places.insert(checkNotNull(first.places.getById("spring")).copy(id = "shelter"))
        first.loseCheckpoints()
        first.expectRetry()
        assertThat(first.places.getById("shelter")).isNotNull()
        assertThat(remote()).isEqualTo(cloud)
    }

    @Test
    fun anAttemptThatNeverReachedDriveStillUploadsAfterCheckpointLoss() = runTest {
        val first = phone()
        first.seed()
        files.beforeCreate = { throw IOException("No connection") }
        first.expectRetry()
        files.beforeCreate = {}
        assertThat(files.records).isEmpty()
        first.loseCheckpoints()
        first.sync()
        assertThat(remote().hike).isEqualTo(first.read())
        assertThat(files.uploads).isEqualTo(1)
    }

    @Test
    fun aFailedAttemptNeverProvesThatTheLocalCopyCanBeOverwritten() = runTest {
        val first = phone()
        val second = phone()
        first.seed(trail.copy(customName = "Never uploaded"))
        files.beforeCreate = { throw IOException("No connection") }
        first.expectRetry()
        files.beforeCreate = {}
        second.seed(trail.copy(customName = "Different copy"))
        second.sync()
        first.loseCheckpoints()
        first.expectRetry()
        assertThat(first.read()?.customName).isEqualTo("Never uploaded")
        assertThat(remote().hike?.customName).isEqualTo("Different copy")
    }

    @Test
    fun aLostFirstReplyCanRebaseAnEditIfTheAttemptedVersionIsStillListed() = runTest {
        val first = phone()
        first.seed()
        files.afterCreate = { throw IOException("Reply lost") }
        first.expectRetry()
        files.afterCreate = {}
        first.places.updateDetails("spring", "Spring", null, "Offline")
        first.loseCheckpoints()
        first.sync()
        assertThat(remote().hike?.places?.single()?.note).isEqualTo("Offline")
        assertThat(remote().version.places.values.single().alternatives).isEmpty()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun recoveringOnlyTheLocalDatabaseDoesNotEraseAnUnsentPlace() = runTest {
        val original = phone()
        val accountKeptInPreferences = DriveConnection(files.account, "kept-writer")
        original.seed()
        original.sync(accountKeptInPreferences)
        assertThat(remote().version.clock).containsExactly("kept-writer", 1L)

        // The corruption recovery copied the healthy portable library, but not its local checkpoint.
        val recovered = phone()
        recovered.seed()
        assertThat(recovered.read()).isNotNull()
        recovered.places.insert(
            checkNotNull(recovered.places.getById("spring")).copy(
                id = "shelter",
                name = "Shelter",
                note = "Saved offline"
            )
        )
        assertThat(recovered.db.local.driveCheckpointDao().forAccount(files.account.id)).isEmpty()
        recovered.sync(accountKeptInPreferences)
        assertThat(remote().hike?.places?.map { it.id }).containsExactly("spring", "shelter")
        assertThat(recovered.places.getByHikeId("hill").map { it.id }).containsExactly("spring", "shelter")
    }

    @Test
    fun replacingOnlyLocalStorageRebasesAnOfflineNoteOnItsPreviousUpload() = runTest {
        val first = phone()
        first.seed()
        first.sync()
        val writer = remote().version.clock.keys.single()
        first.places.updateDetails("spring", "Spring", null, "Water here")
        first.loseCheckpoints()
        first.sync()
        assertThat(remote().version.clock).hasSize(2)
        assertThat(remote().version.clock[writer]).isEqualTo(1L)
        assertThat(remote().hike?.places?.single()?.note).isEqualTo("Water here")
        assertThat(first.places.getById("spring")?.note).isEqualTo("Water here")
    }

    @Test
    fun recoveringAfterAnUnacknowledgedUploadCannotReuseItsPlaceWrite() = runTest {
        val first = phone()
        first.seed()
        first.sync()
        files.afterCreate = { throw IOException("Reply lost") }
        first.places.updateDetails("spring", "Spring", null, "Morning")
        first.expectRetry()
        files.afterCreate = {}
        first.places.updateDetails("spring", "Spring", null, "Evening")
        first.loseCheckpoints()
        first.sync()
        val saved = remote()
        val displayed = checkNotNull(saved.hike).places.single().note
        val other = saved.version.places.values.single().alternatives.single().place.note
        assertThat(listOf(displayed, other)).containsExactly("Morning", "Evening")
    }

    @Test
    fun replacingOnlyLocalStorageDoesNotResurrectAnUnchangedUploadOrDownload() = runTest {
        val (first, second) = paired()
        val third = phone()
        third.sync()
        third.hikes.deleteHikeById("hill")
        third.sync()
        for (copy in listOf(first, second)) {
            copy.loseCheckpoints()
            copy.sync()
            assertThat(copy.read()).isNull()
            assertThat(remote().hike).isNull()
        }
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aCheckpointLeftByAnEarlierRecoveryCannotReintroduceARemovedPlace() = runTest {
        val original = phone()
        original.seed()
        original.sync()
        original.places.deleteById("hill", "spring")
        original.sync()
        val cloud = remote()
        val restored = phone()
        val stale = original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        restored.db.local.driveCheckpointDao().save(stale)
        restored.seed()
        repeat(2) { restored.expectRetry() }
        assertThat(remote()).isEqualTo(cloud)
        assertThat(restored.places.getById("spring")).isNotNull()
    }

    @Test
    fun aCheckpointLeftByAnEarlierRecoveryCannotReviveADeletedHikeEvenAfterARetry() = runTest {
        val original = phone()
        original.seed()
        original.sync()
        original.hikes.deleteHikeById("hill")
        original.sync()

        val restored = phone()
        val stale = original.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        restored.db.local.driveCheckpointDao().save(stale)
        restored.seed()
        repeat(2) { restored.expectRetry() }
        assertThat(remote().hike).isNull()
        assertThat(restored.read()).isNotNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun anUnrelatedTombstoneCannotDeleteOrBeOverwrittenByAnUntrackedCopy() = runTest {
        val first = phone()
        first.seed()
        first.sync()
        first.hikes.deleteHikeById("hill")
        first.sync()

        val other = phone()
        other.seed()
        other.expectRetry()
        assertThat(remote().hike).isNull()
        assertThat(other.read()).isNotNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aRevertedFollowEditCannotResurrectACompactedDeletionAfterRecovery() = runTest {
        val (first, second) = paired()
        second.hikes.updateAutoFollowEnabled("hill", false)
        second.hikes.updateAutoFollowEnabled("hill", true)
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.loseCheckpoints()
        second.sync()
        assertThat(second.read()).isNull()
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun reconnectingTheSameDriveBeforeRecoveryStillRecognizesItsDeletion() = runTest {
        val (first, second) = paired()
        val reconnected = DriveConnection(files.account, "next-writer")
        second.sync(reconnected)
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.loseCheckpoints()
        second.sync(reconnected)
        assertThat(second.read()).isNull()
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aDifferentAccountCannotUseTheReceiptEvenWithTheSameWriterId() = runTest {
        val (first, second) = paired()
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.loseCheckpoints()
        val unrelated = DriveConnection(files.account.copy(id = "unrelated"), "phone-1")
        assertThat(runCatching { second.sync(unrelated) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(second.read()).isNotNull()
        assertThat(remote().hike).isNull()
    }

    @Test
    fun aRetiredAncestorCannotCostTheRecoveredPhoneItsOfflineRename() = runTest {
        val (first, second) = paired()
        first.hikes.updateCustomName("hill", "Agreed")
        first.sync()
        second.sync()
        second.hikes.updateCustomName("hill", "Saved offline")
        second.loseCheckpoints()
        first.hikes.updateAutoFollowEnabled("hill", false)
        first.sync()
        val previous = remote()
        second.seed(trail.copy(id = "lake", places = emptyList(), walks = emptyList()))
        second.expectRetry()
        assertThat(second.read()?.customName).isEqualTo("Saved offline")
        assertThat(files.records.keys.map { it.hikeId }).containsExactly("hill", "lake")
        val kept = files.records.entries.single { it.key.hikeId == "hill" }
        assertThat(codec.decode("hill", kept.value)).isEqualTo(previous)

        // Reverting the local edit restores the last agreed content. Drive can now advance it.
        second.hikes.updateCustomName("hill", "Agreed")
        second.sync()
        assertThat(second.read()).isEqualTo(previous.hike)
    }

    @Test
    fun anOfflineAdditionCannotReintroduceARemovedPlaceAfterLosingTheBase() = runTest {
        val (first, second) = paired()
        val spring = checkNotNull(second.places.getById("spring"))
        second.places.insert(spring.copy(id = "shelter"))
        second.loseCheckpoints()
        first.places.deleteById("hill", "spring")
        first.sync()
        second.expectRetry()
        assertThat(second.places.getById("shelter")).isNotNull()
        assertThat(remote().hike?.places).isEmpty()
    }

    @Test
    fun recoveringAfterReconnectingTheOriginalAccountPreservesAnUnsentRename() = runTest {
        verifyAccountSwitch(reconnectFirst = true)
    }

    @Test
    fun recoveringBeforeReconnectingTheOriginalAccountPreservesAnUnsentRename() = runTest {
        verifyAccountSwitch(reconnectFirst = false)
    }

    private suspend fun TestScope.verifyAccountSwitch(reconnectFirst: Boolean) {
        val (first, second) = paired()
        first.hikes.updateCustomName("hill", "Last synced title")
        first.sync()
        second.sync()
        val account = files.account
        val original = files.records.toMap()
        val other = account.copy(id = "secondary-account", email = "other@example.org")
        files.records.clear()
        second.sync(DriveConnection(other, "secondary-writer"))
        files.records.clear()
        files.records.putAll(original)
        val reconnected = DriveConnection(account, "reconnected-original")
        if (reconnectFirst) second.sync(reconnected)

        second.hikes.updateCustomName("hill", "Unsent on original account")
        second.loseCheckpoints()
        first.hikes.updateAutoFollowEnabled("hill", false)
        first.sync()
        val cloud = remote()
        assertThat(runCatching { second.sync(reconnected) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(second.read()?.customName).isEqualTo("Unsent on original account")
        assertThat(remote()).isEqualTo(cloud)
    }

    @Test
    fun boundedReceiptsKeepAccountDetailsOutAndDeferAfterEviction() = runTest {
        val (first, second) = paired()
        val original = files.records.toMap()
        repeat(9) { index ->
            files.records.clear()
            val account = files.account.copy(id = "account-$index", email = "other-$index@example.org")
            second.sync(DriveConnection(account, "writer-$index"))
        }
        val revision = checkNotNull(second.db.portable.hikeRevisionDao().get("hill"))
        val receipts = checkNotNull(revision.appliedRevision)
        assertThat(receipts.lines()).hasSize(8)
        assertThat(receipts).doesNotContain("account-")
        assertThat(receipts).doesNotContain("writer-")
        assertThat(receipts).doesNotContain("file-")
        assertThat(receipts).doesNotContain("@")

        files.records.clear()
        files.records.putAll(original)
        second.hikes.updateCustomName("hill", "Offline")
        second.loseCheckpoints()
        first.hikes.updateAutoFollowEnabled("hill", false)
        first.sync()
        val cloud = remote()
        second.expectRetry()
        assertThat(second.read()?.customName).isEqualTo("Offline")
        assertThat(remote()).isEqualTo(cloud)
    }

    @Test
    fun aPhotoProtectedCopyStaysPrivateAcrossLocalStorageRecovery() = runTest {
        val (first, second) = paired()
        second.photos.insert(photo())
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.sync()
        second.hikes.updateAutoFollowEnabled("hill", false)
        second.hikes.updateAutoFollowEnabled("hill", true)
        second.loseCheckpoints()
        second.sync()
        assertThat(second.read()).isNotNull()
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(2)
    }
}
