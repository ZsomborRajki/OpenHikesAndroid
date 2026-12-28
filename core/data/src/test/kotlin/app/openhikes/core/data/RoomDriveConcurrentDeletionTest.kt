package app.openhikes.core.data

import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveHike
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveConcurrentDeletionTest : RoomDriveFixture() {
    @Test
    fun deletingTheRenameAfterAnotherPhoneCompactsTheFilesRetiresTheLastEdit() = runTest {
        val (first, second) = overlappingChanges()
        first.sync()
        assertThat(remote().hike?.customName).isEqualTo("Summit")
        second.sync()
        assertDeleted(first, second)
    }

    @Test
    fun anOlderAndANewerPhoneCompactingTheSameFilesCanConvergeWithoutASecondUpload() = runTest {
        val (first, second) = overlappingChanges()
        first.sync()
        val joined = remote()
        addLegacyCompaction(joined)
        val uploads = files.uploads
        val fresh = phone()
        fresh.sync()
        assertThat(remote()).isEqualTo(joined)
        assertThat(files.uploads).isEqualTo(uploads)
        assertThat(fresh.read()).isEqualTo(joined.hike)

        second.sync()
        assertDeleted(first, second)
        fresh.sync()
        assertThat(fresh.read()).isNull()
    }

    @Test
    fun aRecoveredCopyCanRecognizeTheSameMergeWrittenByTwoAppVersions() = runTest {
        verifyRecoveryOfMixedCompaction(subset = false)
    }

    @Test
    fun aRecoveredCopyCanPullAnAdditionFromTwoEncodingsOfTheSameMerge() = runTest {
        verifyRecoveryOfMixedCompaction(subset = true)
    }

    @Test
    fun aRecoveredCopyCannotTreatTwoIndependentWritersAsOneEvenIfTheirHikesMatch() = runTest {
        val (first, _) = paired()
        val content = checkNotNull(first.read())
        val other = DriveHike.changed("hill", content, null, "other")
        files.records[DriveFile("other", "hill")] = codec.encode(other)
        val restored = phone()
        restored.seed(content)
        restored.db.portable.hikeRevisionDao().markArchiveImport("hill", recovering = true)

        restored.expectRetry()
        assertThat(files.records).hasSize(2)
        assertThat(files.uploads).isEqualTo(1)
        assertThat(restored.read()).isEqualTo(content)
    }

    private suspend fun TestScope.verifyRecoveryOfMixedCompaction(subset: Boolean) {
        val (first, second) = overlappingChanges()
        first.sync()
        val joined = remote()
        val content = checkNotNull(joined.hike)
        addLegacyCompaction(joined, if (subset) "later" else "earlier")
        val uploads = files.uploads
        val restored = phone()
        restored.seed(if (subset) content.copy(walks = emptyList()) else content)
        restored.db.portable.hikeRevisionDao().markArchiveImport("hill", recovering = true)

        restored.sync()
        assertThat(remote()).isEqualTo(joined)
        assertThat(files.uploads).isEqualTo(uploads)
        assertThat(restored.read()).isEqualTo(content)
        second.sync()
        restored.sync()
        assertThat(restored.read()).isNull()
    }

    private fun addLegacyCompaction(joined: DriveHike, fileId: String = "earlier") {
        // A phone still running the earlier format finished the same merge independently.
        val legacy = joined.copy(
            version = joined.version.copy(retired = emptySet(), branchDigest = null, branches = emptyList())
        )
        files.records[DriveFile(fileId, "hill")] = codec.encode(legacy)
    }

    @Test
    fun aPendingDeletionWaitsForItsMissingBaseWithoutOverwritingANewerEdit() = runTest {
        val (first, second) = overlappingChanges()
        first.sync()
        val joined = files.records.toMap()
        first.hikes.updateCustomName("hill", "New trail")
        first.sync()
        val newer = remote()
        second.loseCheckpoints()
        val deletion = second.db.portable.hikeRevisionDao().get("hill")
        repeat(2) {
            second.expectRetry()
            assertThat(second.read()).isNull()
            assertThat(second.db.portable.hikeRevisionDao().get("hill")).isEqualTo(deletion)
            assertThat(remote()).isEqualTo(newer)
        }
        files.records.putAll(joined)
        second.sync()
        assertThat(remote().hike?.customName).isEqualTo("New trail")
        assertThat(second.read()).isEqualTo(first.read())
    }

    @Test
    fun deletingTheRenameBeforeCompactionHasTheSameOutcome() = runTest {
        val (first, second) = overlappingChanges()
        second.sync()
        assertDeleted(first, second)
    }

    @Test
    fun aLocalEditFromTheOriginalDeletingPhoneSurvivesAnIncomingTombstone() = runTest {
        val (first, second) = overlappingChanges()
        first.sync()
        first.hikes.updateCustomName("hill", "New trail")
        second.sync()
        assertThat(remote().hike).isNull()
        first.sync()
        second.sync()
        assertThat(remote().hike?.customName).isEqualTo("New trail")
        assertThat(second.read()).isEqualTo(first.read())
    }

    @Test
    fun anEditAfterCompactionSurvivesTheOtherPhonesDeletionEvenAfterCheckpointLoss() = runTest {
        val (first, second) = overlappingChanges()
        first.sync()
        first.loseCheckpoints()
        first.hikes.updateCustomName("hill", "New trail")
        first.sync()
        second.sync()
        first.sync()
        assertThat(remote().hike?.customName).isEqualTo("New trail")
        assertThat(first.read()).isEqualTo(remote().hike)
        assertThat(second.read()).isEqualTo(first.read())
    }

    @Test
    fun deletingOneOfTwoCompactedEditsRemovesOnlyItsNamePlaceAndWalk() = runTest {
        val (first, second) = paired()
        val reader = phone()
        reader.sync()
        first.hikes.updateCustomName("hill", "Summit")
        first.walks.insert(walk("morning"))
        first.places.insert(checkNotNull(first.places.getById("spring")).copy(id = "shelter", sortOrder = 1))
        second.hikes.updateAutoFollowEnabled("hill", false)
        second.walks.insert(walk("evening"))
        second.places.insert(checkNotNull(second.places.getById("spring")).copy(id = "bench", sortOrder = 1))
        val expected = second.read()
        files.beforeCreate = {
            files.beforeCreate = {}
            second.sync()
        }
        first.sync()
        reader.sync()
        assertThat(remote().hike?.walks).hasSize(3)
        first.hikes.deleteHikeById("hill")
        first.sync()
        assertThat(remote().hike).isEqualTo(expected)
        reader.sync()
        second.sync()
        assertThat(reader.read()).isEqualTo(expected)
        assertThat(second.read()).isEqualTo(expected)
        assertThat(first.read()).isEqualTo(expected)
    }

    @Test
    fun unchangedReaderReopensTheJoinBeforeApplyingALateSiblingEvenAfterCheckpointLoss() = runTest {
        val (first, second) = paired()
        first.hikes.updateCustomName("hill", "Summit")
        second.hikes.updateAutoFollowEnabled("hill", false)
        val expected = second.read()
        first.sync()
        val renamed = remote()
        second.sync()
        val checkpoint = second.db.local.driveCheckpointDao().forAccount(files.account.id).single()
        assertThat(checkpoint.versionJson).doesNotContain("Summit")
        assertThat(checkpoint.versionJson).doesNotContain("route")
        val fresh = phone()
        fresh.sync()
        fresh.loseCheckpoints()
        val joined = files.records.toMap()
        val deletion = DriveHike.changed("hill", null, renamed.version, "late")
        files.records[DriveFile("late", "hill")] = codec.encode(deletion)
        // Without the hidden edits the displayed copy cannot stand in for the join.
        files.records.keys.removeAll(joined.keys)
        second.expectRetry()
        assertThat(second.read()?.customName).isEqualTo("Summit")
        files.records.putAll(joined)
        second.sync()
        assertThat(remote().hike).isEqualTo(expected)
        fresh.sync()
        assertThat(fresh.read()).isEqualTo(expected)
    }

    private suspend fun TestScope.overlappingChanges(): Pair<Phone, Phone> {
        val (first, second) = paired()
        first.hikes.deleteHikeById("hill")
        second.hikes.updateCustomName("hill", "Summit")
        files.beforeCreate = {
            files.beforeCreate = {}
            second.sync()
        }
        first.sync()
        assertThat(files.records).hasSize(2)
        second.hikes.deleteHikeById("hill")
        return first to second
    }

    private suspend fun assertDeleted(first: Phone, second: Phone) {
        assertThat(remote().hike).isNull()
        first.sync()
        second.sync()
        assertThat(first.read()).isNull()
        assertThat(second.read()).isNull()
        assertThat(remote().hike).isNull()
    }
}
