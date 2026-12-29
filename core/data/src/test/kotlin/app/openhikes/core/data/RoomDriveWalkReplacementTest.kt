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
    fun upgradeRepairsAPreviouslyAcknowledgedExtraWalkOnceBeforeTheNextRename() = runTest {
        val (first, second) = replacement()
        second.sync()
        second.photos.insert(photo())
        second.legacyReceipt(extraWalk = true)
        assertOutings(second, 3)
        val uploads = files.uploads
        files.reads.clear()
        second.sync()
        assertThat(second.read()).isEqualTo(remote().hike)
        assertOutings(second, 2)
        assertThat(second.photos.hasPhotos("hill")).isTrue()
        assertThat(files.reads).hasSize(1)
        assertThat(files.uploads).isEqualTo(uploads)
        files.reads.clear()
        second.active = true
        second.sync()
        second.active = false
        assertThat(files.reads).isEmpty()

        second.hikes.updateCustomName("hill", "Ridge")
        second.sync()
        first.sync()
        assertThat(remote().hike?.customName).isEqualTo("Ridge")
        assertThat(remote().hike?.walks).isEqualTo(trail.walks)
        assertThat(first.read()).isEqualTo(second.read())
        assertOutings(first, 2)
    }

    @Test
    fun aWalkAddedBeforeUpgradeIsIndistinguishableFromAnObsoleteOne() = runTest {
        val (_, second) = paired()
        second.legacyReceipt(extraWalk = true)
        second.walks.insert(walk("local"))
        second.hikes.updateCustomName("hill", "Offline")
        val local = second.read()
        val cloud = remote()
        second.expectRetry()
        second.loseCheckpoints()
        second.expectRetry()
        assertThat(second.read()).isEqualTo(local)
        assertThat(remote()).isEqualTo(cloud)
    }

    @Test
    fun aLegacyWalkConflictCanSettleWhenAnotherPhoneSyncsTheExactSameHike() = runTest {
        settleLegacyEditAfterRetry(loseCheckpoints = false)
    }

    @Test
    fun anObsoleteFileBesideTheMatchingHikeDoesNotBlockSettlementAfterCheckpointLoss() = runTest {
        settleLegacyEditAfterRetry(loseCheckpoints = true)
    }

    private suspend fun TestScope.settleLegacyEditAfterRetry(loseCheckpoints: Boolean) {
        val (first, second) = paired()
        val original = files.records.toMap()
        second.legacyReceipt(extraWalk = true)
        second.walks.insert(walk("local"))
        second.hikes.updateCustomName("hill", "Offline")
        val local = second.read()
        if (loseCheckpoints) second.loseCheckpoints()
        second.expectRetry()

        // Identical walks are not enough while a different title would be lost.
        first.walks.insert(walk("extra"))
        first.walks.insert(walk("local"))
        first.sync()
        files.records.putAll(original)
        val different = files.records.toMap()
        second.expectRetry()
        assertThat(second.read()).isEqualTo(local)
        assertThat(files.records).isEqualTo(different)

        first.hikes.updateCustomName("hill", "Offline")
        first.sync()
        assertThat(remote().hike).isEqualTo(local)
        files.records.putAll(original)
        val uploads = files.uploads
        second.sync()
        assertThat(remote().hike).isEqualTo(local)
        assertThat(second.read()).isEqualTo(local)
        files.reads.clear()
        second.active = true
        second.sync()
        assertThat(files.reads).isEmpty()
        assertThat(files.uploads).isEqualTo(uploads)
    }

    @Test
    fun aMissingFileOrANewlyActiveWalkCannotAuthorizeLegacyRepair() = runTest {
        val (_, second) = paired()
        second.legacyReceipt(extraWalk = true)
        val cloud = files.records.toMap()
        files.records.clear()
        second.expectRetry()
        assertThat(files.records).isEmpty()
        files.records.putAll(cloud)

        files.afterRead = { second.active = true }
        second.expectRetry()
        assertThat(second.walks.getById("extra")).isNotNull()
        files.afterRead = {}
        second.active = false
        second.sync()
        assertThat(second.read()).isEqualTo(remote().hike)
        assertThat(files.records).isEqualTo(cloud)
    }

    @Test
    fun aCleanLegacyReceiptNeedsNoDownloadAndAllowsNewWalksAfterVerification() = runTest {
        val (_, second) = paired()
        second.legacyReceipt(extraWalk = false)
        files.reads.clear()
        second.sync()
        assertThat(files.reads).isEmpty()
        second.walks.insert(walk("local"))
        second.sync()
        assertThat(remote().hike?.walks?.map { it.id }).containsExactly("outing", "local")
    }

    private suspend fun Phone.legacyReceipt(extraWalk: Boolean) {
        val revisions = db.portable.hikeRevisionDao()
        val saved = db.local.driveCheckpointDao().forAccount(files.account.id).single()
        val receipt = checkNotNull(revisions.get("hill")?.appliedRevision).replace(":live2-", ":live-")
        // The old pull inserted incoming walks and stamped the new revision without deleting extras.
        if (extraWalk) walks.insert(walk("extra"))
        revisions.markApplied("hill", saved.revision, receipt)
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
