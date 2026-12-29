package app.openhikes.core.data

import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.common.sync.DriveHikeCodec
import app.openhikes.core.model.DriveConnection
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
internal class RoomDriveReconcilerTest : RoomDriveFixture() {
    @Test
    fun freshInstallRestoresHikeAndWalksWithoutPhotosOrDeviceStateAndLaterLaunchesOnlyList() = runTest {
        val first = phone()
        val second = phone()
        first.seed()
        first.photos.insert(photo())
        first.hikes.markCommonsPhotosAsked("hill")
        first.local.updateListOrder("hill", 42)
        first.sync()
        assertThat(files.records).hasSize(1)
        val wire = GZIPInputStream(files.records.values.single().inputStream()).bufferedReader().use { it.readText() }
        assertThat(wire.lowercase()).doesNotContain("photo")
        assertThat(wire).doesNotContain("local-asset")
        assertThat(wire).doesNotContain(files.account.email)
        second.sync()
        assertThat(second.read()).isEqualTo(first.read())
        assertThat(second.read()?.route?.last()?.boundary).isEqualTo(RouteBoundary.PAUSED)
        assertThat(second.places.getByHikeId("hill").single().name).isEqualTo("Spring")
        assertThat(second.walks.getByHikeId("hill").single().id).isEqualTo("outing")
        assertThat(second.photos.getAll()).isEmpty()
        assertThat(second.hikes.getHikeById("hill")?.commonsPhotosAsked).isFalse()
        assertThat(second.local.getByHikeId("hill")?.listOrder).isNull()
        first.sync()
        second.sync()
        assertThat(files.lists).isEqualTo(4)
        assertThat(files.reads).hasSize(1)
        assertThat(files.uploads).isEqualTo(1)
        assertThat(files.removals).isEmpty()
    }

    @Test
    fun independentOfflineEditsAndNewWalksOnBothPhonesConvergeWithoutASecondCopy() = runTest {
        val (first, second) = paired()
        first.hikes.updateCustomName("hill", "Family walk")
        first.walks.insert(walk("morning"))
        second.hikes.updateAutoFollowEnabled("hill", false)
        second.walks.insert(walk("sunset"))
        first.sync()
        second.sync()
        first.sync()
        assertThat(second.read()).isEqualTo(first.read())
        val finished = checkNotNull(first.read())
        assertThat(finished.walks.map { it.id }).containsExactly("outing", "morning", "sunset")
        assertThat(finished.autoFollowEnabled).isFalse()
        assertThat(first.follow).containsExactly(false)
        assertThat(finished.customName).isEqualTo("Family walk")
        assertThat(files.records).hasSize(1)
        val writes = files.uploads
        first.sync()
        second.sync()
        assertThat(files.uploads).isEqualTo(writes)
    }

    @Test
    fun remoteEditKeepsLocalPhotosListOrderAndLocalCommonsChoice() = runTest {
        val (first, second) = paired()
        second.photos.insert(photo().copy(placeId = "spring"))
        second.hikes.markCommonsPhotosAsked("hill")
        second.local.updateListOrder("hill", 55)
        first.hikes.updateCustomName("hill", "Summit")
        first.places.deleteById("hill", "spring")
        first.sync()
        second.sync()
        assertThat(second.read()?.customName).isEqualTo("Summit")
        assertThat(second.photos.getById("picture")).isEqualTo(photo())
        assertThat(second.local.getByHikeId("hill")?.listOrder).isEqualTo(55)
        assertThat(second.hikes.getHikeById("hill")?.commonsPhotosAsked).isTrue()
        assertThat(second.places.getByHikeId("hill")).isEmpty()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aChangedLineReachesTheWalkControllerOnceAndPreservesSavedBreaks() = runTest {
        val (first, second) = paired()
        val changed = trail.copy(route = trail.route + ArchivedRoutePoint(43.5, 17.6, 24.0, 9000L))
        val rows = changed.toRestoredRows(emptyMap())
        first.hikes.replaceHikeWithRoute(rows.hike, rows.routeChunks)
        first.sync()
        second.sync()
        val expected = changed.route.map(ArchivedRoutePoint::toRouteCoordinate)
        assertThat(second.reroutes).containsExactly(expected)
        assertThat(second.read()?.route).isEqualTo(changed.route)
        first.hikes.updateCustomName("hill", "Ridge")
        first.sync()
        second.sync()
        assertThat(second.reroutes).containsExactly(expected)
    }

    @Test
    fun deletionTravelsBothWaysAndLeavesOnlyTheTombstone() = runTest {
        val (first, second) = paired()
        second.hikes.deleteHikeById("hill")
        second.sync()
        assertThat(remote().hike).isNull()
        first.sync()
        assertThat(first.hikes.getHikeCount()).isEqualTo(0)
        assertThat(first.local.getByHikeId("hill")).isNull()
        assertThat(first.walks.getAllWalks()).isEmpty()
        assertThat(first.deleted).containsExactly(HikeId("hill"))
        assertThat(first.forgotten).containsExactly(HikeId("hill"))
        val fresh = phone()
        repeat(2) { fresh.sync() }
        assertThat(fresh.hikes.getHikeCount()).isEqualTo(0)
        assertThat(files.records).hasSize(1)
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun anOfflineDeletionCannotDeleteTheSameHikeInANewlyConnectedAccount() = runTest {
        val first = phone()
        first.seed()
        first.sync()
        val hike = files.records.values.single()
        first.hikes.deleteHikeById("hill")

        // A different Drive already contains the same hike, but has never synced with this phone.
        files.records.clear()
        files.records[DriveFile("other-file", "hill")] = hike
        files.account = files.account.copy(id = "other", email = "other@example.org")
        first.sync(DriveConnection(files.account, "new-connection"))
        assertThat(first.read()).isEqualTo(remote().hike)
        assertThat(first.hikes.getHikeCount()).isEqualTo(1)
        assertThat(files.uploads).isEqualTo(1)
        assertThat(files.removals).isEmpty()
    }

    @Test
    fun restoringAHikeAfterSeeingOnlyItsDeletionSyncsItAgain() = runTest {
        val first = phone()
        first.seed()
        first.sync()
        first.hikes.deleteHikeById("hill")
        first.sync()

        val fresh = phone()
        fresh.sync()
        assertThat(fresh.hikes.getHikeCount()).isEqualTo(0)
        fresh.seed(trail.copy(customName = "Restored"))
        fresh.sync()
        first.sync()
        assertThat(first.read()?.customName).isEqualTo("Restored")
        assertThat(files.records).hasSize(1)
        assertThat(files.uploads).isEqualTo(3)
    }

    @Test
    fun deletionLeavesLocalPhotosWithoutResurrectingTheHikeOnOtherDevices() = runTest {
        val (first, second) = paired()
        second.photos.insert(photo())
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.sync()
        second.hikes.markCommonsPhotosAsked("hill")
        second.hikes.updateAutoFollowEnabled("hill", false)
        second.hikes.updateAutoFollowEnabled("hill", true)
        second.sync()
        first.sync()
        assertThat(second.photos.getById("picture")).isEqualTo(photo())
        assertThat(second.read()).isNotNull()
        assertThat(second.deleted).isEmpty()
        assertThat(second.forgotten).isEmpty()
        assertThat(first.read()).isNull()
        assertThat(remote().hike).isNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun offlineWalkAddedBeforeSeeingADeletionSurvivesAndReachesBothPhones() = runTest {
        val (first, second) = paired()
        first.hikes.deleteHikeById("hill")
        second.walks.insert(walk("new"))
        first.sync()
        second.sync()
        first.sync()
        assertThat(first.walks.getById("new")).isNotNull()
        assertThat(first.read()).isEqualTo(second.read())
        assertThat(files.records).hasSize(1)
    }

    @Test
    fun overlappingUploadsNeverRemoveAnUnseenWriteAndTheNextReaderJoinsBothFiles() = runTest {
        val (first, second) = paired()
        first.walks.insert(walk("morning"))
        second.walks.insert(walk("evening"))
        files.beforeCreate = {
            files.beforeCreate = {}
            second.sync()
        }
        first.sync()
        assertThat(files.records).hasSize(2)
        val third = phone()
        third.sync()
        assertThat(files.records).hasSize(1)
        first.sync()
        second.sync()
        assertThat(first.read()).isEqualTo(third.read())
        assertThat(second.read()).isEqualTo(third.read())
        assertThat(first.walks.getAllWalks().map { it.id }).containsExactly("outing", "morning", "evening")
    }

    @Test
    fun anInterruptedReplacementLeavesItsParentAndTheNextLaunchCompletesWithoutAnotherUpload() = runTest {
        val (first, second) = paired()
        first.hikes.updateCustomName("hill", "New title")
        files.afterCreate = { throw IOException("Disconnected after upload") }
        first.expectRetry()
        assertThat(files.records).hasSize(2)
        files.afterCreate = {}
        first.sync()
        second.sync()
        assertThat(second.read()?.customName).isEqualTo("New title")
        assertThat(files.uploads).isEqualTo(2)
        assertThat(files.records).hasSize(1)
    }

    @Test
    fun anEditDuringTheReadPreventsAnOutdatedUploadAttempt() = runTest {
        val (first, second) = paired()
        first.walks.insert(walk("morning"))
        first.sync()
        second.hikes.updateCustomName("hill", "Earlier title")
        val receipts = second.db.portable.hikeRevisionDao()
        val previous = receipts.get("hill")?.appliedRevision
        val uploads = files.uploads
        files.afterRead = { second.hikes.updateCustomName("hill", "Later title") }

        second.expectRetry()
        assertThat(files.uploads).isEqualTo(uploads)
        assertThat(receipts.get("hill")?.appliedRevision).isEqualTo(previous)
        files.afterRead = {}
        second.sync()
        first.sync()
        assertThat(first.read()).isEqualTo(second.read())
        assertThat(remote().hike?.customName).isEqualTo("Later title")
        assertThat(first.walks.getAllWalks().map { it.id }).containsExactly("outing", "morning")
    }

    @Test
    fun anEditDuringAPlainUploadIsRetriedWithTheNewerTitle() = runTest {
        val (first, second) = paired()
        first.hikes.updateCustomName("hill", "First")
        files.afterCreate = { first.hikes.updateCustomName("hill", "Second") }

        first.expectRetry()
        assertThat(first.read()?.customName).isEqualTo("Second")
        files.afterCreate = {}
        first.sync()
        second.sync()
        assertThat(remote().hike?.customName).isEqualTo("Second")
        assertThat(second.read()).isEqualTo(first.read())
    }

    @Test
    fun aLocalEditDuringDownloadIsRetriedInsteadOfOverwritten() = runTest {
        val (first, second) = paired()
        first.hikes.updateAutoFollowEnabled("hill", false)
        first.sync()
        files.afterRead = { second.hikes.updateCustomName("hill", "While downloading") }
        second.expectRetry()
        files.afterRead = {}
        assertThat(second.read()?.customName).isEqualTo("While downloading")
        second.sync()
        first.sync()
        assertThat(first.read()).isEqualTo(second.read())
        assertThat(first.read()?.customName).isEqualTo("While downloading")
        assertThat(first.read()?.autoFollowEnabled).isFalse()
    }

    @Test
    fun ifTheUploadReplyIsLostALaterDeleteStillReachesDrive() = runTest {
        val first = phone()
        first.seed()
        files.afterCreate = { throw IOException("Reply lost") }
        first.expectRetry()
        assertThat(files.records).hasSize(1)
        files.afterCreate = {}
        first.hikes.deleteHikeById("hill")
        first.sync()
        assertThat(remote().hike).isNull()
        assertThat(files.records).hasSize(1)
    }

    @Test
    fun invalidRemoteDataDoesNotGetReplacedOrPreventAnUnrelatedHikeFromSyncing() = runTest {
        val first = phone()
        first.seed()
        first.seed(trail.copy(id = "lake", places = emptyList(), walks = emptyList()))
        val bad = DriveFile("damaged", "hill")
        files.records[bad] = byteArrayOf(1, 2, 3)
        first.expectRetry()
        assertThat(files.removals).isEmpty()
        assertThat(files.records.keys.map { it.hikeId }).containsExactly("hill", "lake")
        assertThat(first.read()).isNotNull()
    }

    @Test
    fun aMissingFileIsNeverADeletion() = runTest {
        val (first, second) = paired()
        files.records.clear()
        second.sync()
        first.sync()
        assertThat(first.read()).isNotNull()
        assertThat(second.read()).isNotNull()
        assertThat(files.records).hasSize(1)
    }

    @Test
    fun skipsRecordingsWalksAndOpenEditorsUntilTheTrailIsFree() = runTest {
        val (first, second) = paired()
        val draft = trail.copy(id = "draft", places = emptyList(), walks = emptyList()).toRestoredRows(emptyMap())
        second.hikes.insertHikeWithRoute(draft.hike.copy(isRecording = true), draft.routeChunks)
        first.hikes.deleteHikeById("hill")
        first.sync()
        second.active = true
        second.expectRetry()
        second.active = false
        second.changes.editing = setOf(HikeId("hill"))
        second.expectRetry()
        val rename = second.changes.beginRename(HikeId("hill"))
        second.changes.editing = emptySet()
        second.expectRetry()
        assertThat(second.deleted).isEmpty()
        rename.close()
        second.local.upsertWalkInProgress("hill", "local")
        second.expectRetry()
        assertThat(second.hikes.getHikeById("hill")).isNotNull()
        second.local.clearWalkInProgress("hill")
        second.sync()
        assertThat(second.hikes.getHikeById("hill")).isNull()
        assertThat(second.hikes.getRecordingHikeIds()).containsExactly("draft")
        assertThat(files.records.keys.map { it.hikeId }).containsExactly("hill")
    }

    @Test
    fun childKeyCollisionNeverStealsAWalkFromAnotherHike() = runTest {
        val first = phone()
        val second = phone()
        first.seed()
        first.sync()
        second.seed(trail.copy(id = "lake", places = emptyList()))
        second.expectRetry()
        assertThat(second.walks.getById("outing")?.hikeId).isEqualTo("lake")
        assertThat(second.hikes.getHikeById("hill")).isNull()
        assertThat(second.places.getById("spring")).isNull()
    }

    @Test
    fun aPulledHikeWhoseCheckpointFailedDoesNotUndoALaterDeletion() = runTest {
        val first = phone()
        val second = phone()
        first.seed()
        first.sync()

        second.failCheckpoint()

        first.hikes.deleteHikeById("hill")
        first.sync()
        assertThat(remote().hike).isNull()
        second.sync()
        assertThat(remote().hike).isNull()
        assertThat(second.read()).isNull()
        assertThat(files.uploads).isEqualTo(2)
    }

    @Test
    fun aLocalDeleteAfterAnInterruptedPullStillReachesDrive() = runTest {
        val first = phone()
        val second = phone()
        first.seed()
        first.sync()
        second.failCheckpoint()
        second.hikes.deleteHikeById("hill")
        second.sync()
        assertThat(remote().hike).isNull()
        assertThat(second.db.local.driveCheckpointDao().pending()).isEmpty()
    }

    @Test
    fun aRolledBackPullDoesNotAdvanceTheLocalCheckpoint() = runTest {
        val (first, second) = paired()
        first.hikes.updateCustomName("hill", "New on Drive")
        first.sync()
        val portable = second.db.portable.openHelper.writableDatabase
        portable.execSQL(
            "CREATE TRIGGER stop_receipt BEFORE UPDATE OF applied_revision ON hike_revisions " +
                "BEGIN SELECT RAISE(ABORT, 'commit failed'); END"
        )
        assertThat(runCatching { second.sync() }.isFailure).isTrue()
        portable.execSQL("DROP TRIGGER stop_receipt")
        assertThat(second.read()?.customName).isNull()
        second.hikes.updateAutoFollowEnabled("hill", false)
        second.sync()
        assertThat(second.read()?.customName).isEqualTo("New on Drive")
        assertThat(remote().hike?.autoFollowEnabled).isFalse()
    }

    @Test
    fun firstContactMergesDistinctPlacesInOnePass() = runTest {
        val first = phone()
        val second = phone()
        val spring = trail.places.single()
        first.seed(trail.copy(places = listOf(spring, spring.copy(id = "shelter"))))
        second.seed(trail.copy(places = listOf(spring, spring.copy(id = "viewpoint"))))
        first.sync()
        second.sync()
        assertThat(second.read()?.places?.map { it.id }).containsExactly("spring", "shelter", "viewpoint")
        assertThat(second.read()).isEqualTo(remote().hike)
        assertThat(files.uploads).isEqualTo(2)
        assertThat(second.db.local.driveCheckpointDao().pending()).isEmpty()
    }

    @Test
    fun aLocalEditDuringFirstContactUploadStillPreventsTheMergeFromOverwritingIt() = runTest {
        val first = phone()
        val second = phone()
        val spring = trail.places.single()
        first.seed(trail.copy(places = listOf(spring.copy(id = "shelter"))))
        second.seed()
        first.sync()
        files.afterCreate = { second.hikes.updateCustomName("hill", "While uploading") }
        second.expectRetry()
        assertThat(second.read()?.customName).isEqualTo("While uploading")
        assertThat(second.read()?.places?.map { it.id }).containsExactly("spring")
        files.afterCreate = {}
        second.sync()
        assertThat(remote().hike?.customName).isEqualTo("While uploading")
        assertThat(second.read()?.places?.map { it.id }).containsExactly("spring", "shelter")
        assertThat(second.read()).isEqualTo(remote().hike)
    }

    @Test
    fun twoIndependentlyAddedPlacesBothSurviveSync() = runTest {
        val (first, second) = paired()
        first.places.insert(checkNotNull(first.places.getById("spring")).copy(id = "viewpoint", name = "Viewpoint"))
        second.places.insert(checkNotNull(second.places.getById("spring")).copy(id = "shelter", name = "Shelter"))
        first.sync()
        second.sync()
        first.sync()
        assertThat(first.places.getByHikeId("hill").map { it.id }).containsExactly("spring", "viewpoint", "shelter")
        assertThat(second.places.getByHikeId("hill").map { it.id }).containsExactly("spring", "viewpoint", "shelter")
    }

    @Test
    fun aFreshPhoneRecoversWhenThreeLargeSiblingsPrecedeTheirJoinedUpload() = runTest {
        val siblings = listOf("a", "b", "c").map {
            DriveHike.changed(trail.id, trail.copy(customName = it, rawRoutePointCount = 0), null, it)
        }
        val joined = DriveHike.merge(siblings)
        val versions = siblings + joined
        versions.forEachIndexed { index, record ->
            files.records[DriveFile("file-$index", trail.id)] = codec.encode(record)
        }
        val sizes = files.records.values.map { bytes ->
            GZIPInputStream(bytes.inputStream()).use { it.readBytes().size.toLong() }
        }
        val limit = sizes.max()
        assertThat(sizes.take(3).sum()).isGreaterThan(limit * 2)
        val fresh = phone(DriveHikeCodec(EnglishHikeTitleWords, LibraryArchiveLimits(maxHikeRecordBytes = limit)))
        fresh.sync()
        assertThat(fresh.read()).isEqualTo(joined.hike)
        assertThat(files.reads).hasSize(4)
        assertThat(files.uploads).isEqualTo(0)
        assertThat(remote()).isEqualTo(joined)
    }
}
