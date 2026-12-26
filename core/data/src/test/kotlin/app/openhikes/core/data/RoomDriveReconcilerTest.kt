package app.openhikes.core.data

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPlace
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.ArchivedWalk
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.sync.DriveFile
import app.openhikes.core.common.sync.DriveGrant
import app.openhikes.core.common.sync.DriveHike
import app.openhikes.core.common.sync.DriveHikeCodec
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.model.DriveConnection
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.FakeDriveFiles
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RoomDriveReconcilerTest {
    private val codec = DriveHikeCodec(EnglishHikeTitleWords)
    private val files = FakeDriveFiles()
    private val access = DriveGrant.Access("token")
    private val phones = mutableListOf<Phone>()
    private val trail = ArchivedHike(
        id = "hill",
        title = "High point",
        distanceMeters = 400.0,
        dateEpochMillis = 39L,
        route = listOf(
            ArchivedRoutePoint(43.2, 17.3, 10.0, 1000L),
            ArchivedRoutePoint(43.3, 17.4, 20.0, 2000L),
            ArchivedRoutePoint(43.4, 17.5, 22.0, 7000L, boundary = RouteBoundary.PAUSED)
        ),
        places = listOf(ArchivedPlace("spring", 43.2, 17.3, name = "Spring")),
        walks = listOf(ArchivedWalk("outing", 11L, 14L, 42.0, 3.0))
    )

    @After
    fun close() {
        for (phone in phones) {
            phone.db.portable.close()
            phone.db.local.close()
        }
    }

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

    private fun TestScope.phone(reader: DriveHikeCodec = codec) =
        Phone(StandardTestDispatcher(testScheduler), reader).also { phones.add(it) }

    private suspend fun TestScope.paired(): Pair<Phone, Phone> {
        val first = phone()
        val second = phone()
        first.seed()
        first.sync()
        second.sync()
        return first to second
    }

    private fun remote(): DriveHike = codec.decode("hill", files.records.values.single())

    private fun photo() = HikePhotoEntity("picture", "hill", 83L, assetLocalIdentifier = "local-asset")

    private fun walk(id: String) = HikeWalkEntity(id, "hill", 77L, 123L, 300.0, 10.0)

    private inner class Phone(dispatcher: CoroutineDispatcher, reader: DriveHikeCodec) : DriveLibraryEffects {
        val db = OpenHikesDatabases.inMemory(ApplicationProvider.getApplicationContext())
        val hikes = db.portable.hikeDao()
        val photos = db.portable.hikePhotoDao()
        val walks = db.portable.hikeWalkDao()
        val places = db.portable.trailPointDao()
        val local = db.local.hikeLocalStateDao()
        val changes = DriveLibraryChanges()
        val deleted = mutableListOf<HikeId>()
        var active = false
        private val connection = DriveConnection(files.account, "phone-${phones.size}")
        val forgotten = mutableListOf<HikeId>()
        val reroutes = mutableListOf<List<RouteCoordinate>>()
        val follow = mutableListOf<Boolean>()
        private val controller = DriveWalks(
            isActive = { active },
            onDeleted = { forgotten += it },
            onRerouted = { _, route -> reroutes.add(route) },
            commitFollow = { _, enabled, commit -> commit().also { if (it) follow.add(enabled) } }
        )
        private val library = DriveLibrary(db, reader, this, controller, changes, dispatcher, dispatcher)
        private val reconciler = RoomDriveReconciler(db, library, files, reader, dispatcher, dispatcher)

        suspend fun seed(archive: ArchivedHike = trail) {
            val rows = archive.toRestoredRows(emptyMap())
            hikes.insertHikeWithRoute(rows.hike, rows.routeChunks)
            places.insertAll(rows.places)
            rows.walks.forEach { walks.insert(it) }
            local.upsert(rows.localState)
        }

        suspend fun read() = library.read("hill").hike

        suspend fun sync(asConnection: DriveConnection = connection) = reconciler.sync(asConnection, access)

        fun loseCheckpoints() {
            db.local.openHelper.writableDatabase.execSQL("DELETE FROM drive_checkpoints")
        }

        suspend fun failCheckpoint() {
            val device = db.local.openHelper.writableDatabase
            device.execSQL(
                "CREATE TRIGGER stop_checkpoint BEFORE INSERT ON drive_checkpoints " +
                    "BEGIN SELECT RAISE(ABORT, 'checkpoint failed'); END"
            )
            assertThat(runCatching { sync() }.isFailure).isTrue()
            assertThat(read()).isEqualTo(trail.copy(rawRoutePointCount = 0))
            device.execSQL("DROP TRIGGER stop_checkpoint")
        }

        suspend fun expectRetry() {
            assertThat(runCatching { sync() }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        }

        override suspend fun applyChange(id: HikeId, change: suspend () -> Boolean) = change()

        override suspend fun deleted(id: HikeId) {
            deleted.add(id)
        }

        override suspend fun rerouted(id: HikeId, route: List<RouteCoordinate>) = Unit
    }
}
