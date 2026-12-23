package app.openhikes.core.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedRoutePoint
import app.openhikes.core.common.backup.LibraryArchiveCodec
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveWriter
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeOriginalRouteChunkEntity
import app.openhikes.core.database.entity.HikeRawRouteChunkEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEdit
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A backup is complete only when every stored route line (current, pre-edit, and raw) and the edit
 * record read back whole, and a restore never turns a damaged line into a walked one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibraryBackupRouteIntegrityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val phones = mutableListOf<BackupTestPhone>()
    private val fileIo = InMemoryLibraryArchiveFileIo()

    @After
    fun tearDown() {
        phones.forEach(BackupTestPhone::close)
    }

    @Test
    fun backupRefusesTruncatedRouteBlobMissingChunksAndUnexpectedPointCountBeforeOpeningDestination() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fivePoints = fivePointRouteWithPause()
        val fivePointDistance = RouteGeometry.routeLengthMeters(fivePoints)
        val encoded = RouteBlobCodec.encode(fivePoints)
        val multiChunks = RouteBlobCodec.encodeChunked(fivePoints, maxChunkBytes = 32)
        assertThat(multiChunks.size).isAtLeast(3)

        val corruptionCases = listOf(
            // Truncated blob (last byte missing).
            { expectedCount: Int -> expectedCount to listOf(0 to encoded.copyOf(encoded.size - 1)) },
            // Missing all chunks while routePointCount > 0.
            { expectedCount: Int -> expectedCount to emptyList<Pair<Int, ByteArray>>() },
            // Missing middle chunk.
            { expectedCount: Int ->
                expectedCount to multiChunks.mapIndexedNotNull { idx, bytes ->
                    if (idx == 1) null else idx to bytes
                }
            },
            // Missing last chunk.
            { expectedCount: Int ->
                expectedCount to multiChunks.dropLast(1).mapIndexed { idx, bytes -> idx to bytes }
            },
            // Unexpected point count (valid 4-point blob for a hike claiming 5 points).
            { expectedCount: Int ->
                expectedCount to listOf(0 to RouteBlobCodec.encode(fivePoints.dropLast(1)))
            }
        )

        for (buildCorrupt in corruptionCases) {
            val source = newPhone(dispatcher)
            val (expectedCount, chunks) = buildCorrupt(fivePoints.size)
            val hike = finishedHikeEntity(
                id = "corrupt-route-hike",
                distanceMeters = fivePointDistance,
                routePointCount = expectedCount
            )
            source.db.hikeDao().insertHikeWithRoute(
                hike,
                chunks.map { (idx, blob) -> HikeRouteChunkEntity(hike.id, idx, blob) }
            )
            val existingBackup = byteArrayOf(1, 2, 3, 4)
            fileIo.deleted.clear()
            fileIo.opened.clear()
            fileIo.documents[BACKUP_URI] = ByteArray(0)
            fileIo.documents[FIRST_BACKUP_URI] = existingBackup.copyOf()

            assertThat(source.backup.backUp(BACKUP_URI)).isEqualTo(UNREADABLE_TEST_HIKE)
            assertThat(source.backup.backUp(FIRST_BACKUP_URI)).isEqualTo(UNREADABLE_TEST_HIKE)
            assertThat(fileIo.opened).isEmpty()
            assertThat(fileIo.deleted).containsExactly(BACKUP_URI)
            assertThat(fileIo.documents).doesNotContainKey(BACKUP_URI)
            assertThat(fileIo.documents.getValue(FIRST_BACKUP_URI)).isEqualTo(existingBackup)
            assertThat(source.db.hikeDao().getHikeById(hike.id)).isEqualTo(hike)
        }
    }

    @Test
    fun backupRefusesDamagedPreEditOrRawRouteWithoutWriting() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fivePoints = fivePointRouteWithPause()
        val intactBlob = RouteBlobCodec.encode(fivePoints)
        val truncatedBlob = intactBlob.copyOf(intactBlob.size - 1)
        val edit = RouteEdit(
            original = RouteEdit.Original(distanceMeters = 33.36, dateEpochMillis = 1_780_000_000_000L)
        )

        // Damaged pre-edit (original) route blob.
        val damagedOriginal = newPhone(dispatcher)
        val originalHike = finishedHikeEntity(
            id = "damaged-original",
            distanceMeters = 33.36,
            routePointCount = fivePoints.size,
            routeEditJson = encodeRouteEdit(edit)
        )
        damagedOriginal.db.hikeDao().insertHikeWithRoute(
            originalHike,
            listOf(HikeRouteChunkEntity(originalHike.id, 0, intactBlob))
        )
        damagedOriginal.db.hikeDao().insertOriginalRouteChunks(
            listOf(HikeOriginalRouteChunkEntity(originalHike.id, 0, truncatedBlob))
        )
        fileIo.opened.clear()
        fileIo.documents[BACKUP_URI] = ByteArray(0)
        assertThat(damagedOriginal.backup.backUp(BACKUP_URI)).isEqualTo(UNREADABLE_TEST_HIKE)
        assertThat(fileIo.opened).isEmpty()

        // Missing original route chunks when RouteEdit.Original expects undo history.
        val missingOriginal = newPhone(dispatcher)
        missingOriginal.db.hikeDao().insertHikeWithRoute(
            originalHike.copy(id = "missing-original"),
            listOf(HikeRouteChunkEntity("missing-original", 0, intactBlob))
        )
        fileIo.opened.clear()
        fileIo.documents[BACKUP_URI] = ByteArray(0)
        assertThat(missingOriginal.backup.backUp(BACKUP_URI)).isEqualTo(UNREADABLE_TEST_HIKE)
        assertThat(fileIo.opened).isEmpty()

        // Damaged raw route blob.
        val damagedRaw = newPhone(dispatcher)
        val rawHike = finishedHikeEntity(
            id = "damaged-raw",
            distanceMeters = 33.36,
            routePointCount = fivePoints.size
        )
        damagedRaw.db.hikeDao().insertHikeWithRoute(
            rawHike,
            listOf(HikeRouteChunkEntity(rawHike.id, 0, intactBlob))
        )
        damagedRaw.db.hikeDao().insertRawRouteChunks(
            listOf(HikeRawRouteChunkEntity(rawHike.id, 0, truncatedBlob))
        )
        fileIo.opened.clear()
        fileIo.documents[BACKUP_URI] = ByteArray(0)
        assertThat(damagedRaw.backup.backUp(BACKUP_URI)).isEqualTo(UNREADABLE_TEST_HIKE)
        assertThat(fileIo.opened).isEmpty()
    }

    @Test
    fun backupRefusesAMissingRawTraceTheHikeSaysItKeptButNotOneItNeverKept() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fivePoints = fivePointRouteWithPause()
        val routeChunk = { id: String -> listOf(HikeRouteChunkEntity(id, 0, RouteBlobCodec.encode(fivePoints))) }

        // A matched recording keeps its raw trace even when no reversible assembly (nothing that
        // reads the trace) was verified, so only the stored count says the trace belongs there.
        fun hike(id: String, rawPoints: Int?) = finishedHikeEntity(
            id = id,
            distanceMeters = 33.36,
            routePointCount = fivePoints.size,
            rawRoutePointCount = rawPoints
        )

        val lostTrace = newPhone(dispatcher)
        lostTrace.db.hikeDao().insertHikeWithRoute(hike("lost-trace", rawPoints = 6), routeChunk("lost-trace"))
        fileIo.opened.clear()
        fileIo.documents[BACKUP_URI] = ByteArray(0)
        assertThat(lostTrace.backup.backUp(BACKUP_URI)).isEqualTo(UNREADABLE_TEST_HIKE)
        assertThat(fileIo.opened).isEmpty()

        val shortTrace = newPhone(dispatcher)
        shortTrace.db.hikeDao().insertHikeWithRoute(hike("short-trace", rawPoints = 6), routeChunk("short-trace"))
        shortTrace.db.hikeDao().insertRawRouteChunks(
            listOf(HikeRawRouteChunkEntity("short-trace", 0, RouteBlobCodec.encode(fivePoints)))
        )
        fileIo.opened.clear()
        fileIo.documents[BACKUP_URI] = ByteArray(0)
        assertThat(shortTrace.backup.backUp(BACKUP_URI)).isEqualTo(UNREADABLE_TEST_HIKE)
        assertThat(fileIo.opened).isEmpty()

        // No trace kept (count 0) and a row from before the count was kept both back up.
        val noTrace = newPhone(dispatcher)
        noTrace.db.hikeDao().insertHikeWithRoute(hike("no-trace", rawPoints = 0), routeChunk("no-trace"))
        noTrace.db.hikeDao().insertHikeWithRoute(hike("unmarked", rawPoints = null), routeChunk("unmarked"))
        assertThat(noTrace.backup.backUp(BACKUP_URI))
            .isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 2, photoCount = 0))
    }

    @Test
    fun signalGapsThatKeptNoTraceRoundTripTheirCheckRouteState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val gap = recordingBesideTrail(longitude = 12.80000)
        // Bridged on the trail the fixes were already on: only the count in the backup says that
        // this hike never had a trace.
        val bridged = recordingBesideTrail(longitude = 12.83100, latitudes = listOf(47.71800, 47.72180))
        assertThat(bridged.assembly!!.checks.single().savedChoice).isEqualTo(RouteCheck.Choice.Matched)
        val recordings = mapOf("gap" to gap, "gap-uncounted" to gap, "bridged" to bridged)
        for ((id, prepared) in recordings) {
            assertThat(prepared.rawRoute).isEmpty()
            saveRecording(source, id, prepared)
        }
        // Saved by a build from before the trace's point count was stored.
        source.forgetRawPointCount("gap-uncounted")

        assertThat(source.backup.backUp(BACKUP_URI))
            .isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 3, photoCount = 0))
        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 3, alreadyPresentCount = 0, unreadableCount = 0)
        )

        for ((id, prepared) in recordings) {
            assertSamePortableRows(source, fresh, id)
            val restored = fresh.db.hikeDao().getHikeById(id)!!
            val edit = decodeRouteEdit(restored.routeEditJson)!!
            assertThat(edit.assembly).isEqualTo(prepared.assembly)
            assertThat(edit.isOwedALook).isTrue()
            assertThat(restored.rawRoutePointCount).isEqualTo(0)
        }
        assertThat(fresh.backup.backUp(FIRST_BACKUP_URI))
            .isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 3, photoCount = 0))
    }

    @Test
    fun restoreCountsAHikeWhoseCountedTraceIsMissingAsUnreadableAndLeavesItForAGoodBackup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val matched = recordingBesideTrail(longitude = 12.83105)
        val whole = ArchivedHike(
            id = "with-checks",
            title = "Test Hike",
            distanceMeters = matched.distanceMeters,
            dateEpochMillis = matched.startedAtEpochMillis,
            routeEdit = LibraryArchiveCodec.encodeRouteEdit(RouteEdit(assembly = matched.assembly)),
            route = matched.route.map(ArchivedRoutePoint::from),
            rawRoute = matched.rawRoute.map(ArchivedRoutePoint::from),
            rawRoutePointCount = matched.rawRoute.size
        )
        val hikes = listOf(whole, whole.copy(id = "without-checks", routeEdit = null))
        val damaged = hikes.map { it.copy(rawRoute = emptyList()) }
        fileIo.documents[DAMAGED_URI] = archiveOf(*damaged.toTypedArray())
        fileIo.documents[BACKUP_URI] = archiveOf(*hikes.toTypedArray())

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(DAMAGED_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 0, alreadyPresentCount = 0, unreadableCount = 2)
        )
        for (hike in hikes) assertThat(fresh.db.hikeDao().getHikeById(hike.id)).isNull()

        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 2, alreadyPresentCount = 0, unreadableCount = 0)
        )
        for (hike in hikes) {
            assertThat(fresh.db.hikeDao().getHikeById(hike.id)?.rawRoutePointCount).isEqualTo(matched.rawRoute.size)
        }
    }

    @Test
    fun aMatchedRecordingWhoseTraceIsLostStopsTheBackupByNameWithOrWithoutItsCount() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prepared = recordingBesideTrail(longitude = 12.83105)
        assertThat(prepared.rawRoute).isNotEmpty()

        for (isCounted in listOf(true, false)) {
            val source = newPhone(dispatcher)
            saveRecording(source, "healthy", recordingBesideTrail(longitude = 12.80000))
            saveRecording(source, "lost", prepared, customName = "Sunday ridge")
            if (!isCounted) source.forgetRawPointCount("lost")
            source.db.hikeDao().deleteRawRouteChunks("lost")
            fileIo.opened.clear()
            fileIo.documents[BACKUP_URI] = ByteArray(0)

            assertThat(source.backup.backUp(BACKUP_URI))
                .isEqualTo(UNREADABLE_TEST_HIKE.copy(hikeTitle = "Sunday ridge"))
            assertThat(fileIo.opened).isEmpty()
        }
    }

    @Test
    fun aBackupFromBeforeTheTraceCountKeepsAGapsStateAndDropsOneWhoseTraceIsLost() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        fun archived(id: String, prepared: PreparedRecording) = ArchivedHike(
            id = id,
            title = id,
            distanceMeters = prepared.distanceMeters,
            dateEpochMillis = prepared.startedAtEpochMillis,
            routeEdit = LibraryArchiveCodec.encodeRouteEdit(RouteEdit(assembly = prepared.assembly)),
            route = prepared.route.map(ArchivedRoutePoint::from)
        )
        val gap = recordingBesideTrail(longitude = 12.80000)
        val matched = recordingBesideTrail(longitude = 12.83105)
        fileIo.documents[BACKUP_URI] = archiveOf(archived("gap", gap), archived("lost", matched))

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 2, alreadyPresentCount = 0, unreadableCount = 0)
        )

        val dao = fresh.db.hikeDao()
        assertThat(decodeRouteEdit(dao.getHikeById("gap")?.routeEditJson)?.assembly).isEqualTo(gap.assembly)
        assertThat(dao.getHikeById("lost")?.routeEditJson).isNull()
        assertThat(dao.getHikeById("lost")?.routePointCount).isEqualTo(matched.route.size)
    }

    @Test
    fun backupRefusesAnEditRecordThatNoLongerDecodes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val fivePoints = fivePointRouteWithPause()
        val editJson = encodeRouteEdit(
            RouteEdit(original = RouteEdit.Original(distanceMeters = 33.36, dateEpochMillis = 1_780_000_000_000L))
        )!!
        val hike = finishedHikeEntity(
            id = "truncated-edit",
            distanceMeters = 33.36,
            routePointCount = fivePoints.size,
            routeEditJson = editJson.dropLast(1)
        )
        source.db.hikeDao().insertHikeWithRoute(
            hike,
            listOf(HikeRouteChunkEntity(hike.id, 0, RouteBlobCodec.encode(fivePoints)))
        )
        source.db.hikeDao().insertOriginalRouteChunks(
            listOf(HikeOriginalRouteChunkEntity(hike.id, 0, RouteBlobCodec.encode(fivePoints)))
        )
        fileIo.opened.clear()
        fileIo.documents[BACKUP_URI] = ByteArray(0)

        assertThat(source.backup.backUp(BACKUP_URI)).isEqualTo(UNREADABLE_TEST_HIKE)
        assertThat(fileIo.opened).isEmpty()
        assertThat(source.db.hikeDao().getHikeById(hike.id)).isEqualTo(hike)
    }

    @Test
    fun backupNamesThePartialFileWhenRouteBecomesUnreadableAfterPreflight() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val fivePoints = fivePointRouteWithPause()
        val intactBlob = RouteBlobCodec.encode(fivePoints)
        val hike = finishedHikeEntity(
            id = "mutated-after-preflight",
            distanceMeters = RouteGeometry.routeLengthMeters(fivePoints),
            routePointCount = fivePoints.size
        )
        source.db.hikeDao().insertHikeWithRoute(hike, listOf(HikeRouteChunkEntity(hike.id, 0, intactBlob)))
        fileIo.opened.clear()
        fileIo.deleted.clear()
        fileIo.onWriteOpen = {
            source.db.hikeDao().insertRouteChunks(
                listOf(HikeRouteChunkEntity(hike.id, 0, intactBlob.copyOf(intactBlob.size - 1)))
            )
        }

        val outcome = source.backup.backUp(BACKUP_URI)
        fileIo.onWriteOpen = null

        assertThat(outcome).isEqualTo(UNREADABLE_TEST_HIKE.copy(incompleteFile = BACKUP_URI.substringAfterLast('/')))
        assertThat(fileIo.opened).containsExactly(BACKUP_URI)
        assertThat(fileIo.deleted).isEmpty()
        assertThat(fileIo.documents).containsKey(BACKUP_URI)
        assertThat(source.db.hikeDao().getHikeById(hike.id)).isEqualTo(hike)
    }

    @Test
    fun routeLessRecordAndIntactEditedHikeWithBreaksRoundTripToFreshPhone() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = newPhone(dispatcher)
        val routeLess = finishedHikeEntity(id = "route-less", distanceMeters = 0.0, routePointCount = 0)
        source.db.hikeDao().insertHike(routeLess)

        val current = fivePointRouteWithPause().map { it.copy(elevationMeters = 0.0) }
        val original = current + RouteCoordinate(0.0103, 0.0)
        val raw = listOf(RouteCoordinate(0.0, 0.0001)) + original
        val edit = RouteEdit(
            original = RouteEdit.Original(
                distanceMeters = RouteGeometry.routeLengthMeters(original),
                dateEpochMillis = 1_780_000_000_000L
            ),
            trimStartMeters = 0.0,
            trimEndMeters = RouteGeometry.routeLengthMeters(current)
        )
        val edited = finishedHikeEntity(
            id = "edited-with-breaks",
            distanceMeters = RouteGeometry.routeLengthMeters(current),
            routePointCount = current.size,
            routeEditJson = encodeRouteEdit(edit),
            rawRoutePointCount = raw.size
        )
        source.db.hikeDao().insertHikeWithRoute(
            edited,
            RouteBlobCodec.encodeChunked(current).mapIndexed { i, blob -> HikeRouteChunkEntity(edited.id, i, blob) }
        )
        source.db.hikeDao().insertOriginalRouteChunks(
            RouteBlobCodec.encodeChunked(original)
                .mapIndexed { i, blob -> HikeOriginalRouteChunkEntity(edited.id, i, blob) }
        )
        source.db.hikeDao().insertRawRouteChunks(
            RouteBlobCodec.encodeChunked(raw).mapIndexed { i, blob -> HikeRawRouteChunkEntity(edited.id, i, blob) }
        )

        assertThat(source.backup.backUp(BACKUP_URI))
            .isEqualTo(LibraryBackupOutcome.BackedUp(hikeCount = 2, photoCount = 0))

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 2, alreadyPresentCount = 0, unreadableCount = 0)
        )
        assertThat(fresh.db.hikeDao().getHikeById(routeLess.id)?.routePointCount).isEqualTo(0)
        assertThat(fresh.db.hikeDao().getRouteChunks(routeLess.id)).isEmpty()
        assertSamePortableRows(source, fresh, edited.id)
        val restoredEdited = fresh.db.hikeDao().getHikeById(edited.id)!!
        assertThat(decodeRouteEdit(restoredEdited.routeEditJson)).isEqualTo(edit)
        assertThat(restoredEdited.rawRoutePointCount).isEqualTo(raw.size)
        assertThat(fresh.db.hikeDao().getHikeById(routeLess.id)?.rawRoutePointCount).isEqualTo(0)
        val restoredCurrent = RouteBlobCodec.decodeChunks(
            fresh.db.hikeDao().getRouteChunks(edited.id).map { it.chunkBlob }
        )
        assertThat(restoredCurrent.map { it.boundary })
            .containsExactly(null, null, RouteBoundary.PAUSED, null, null)
            .inOrder()
        assertThat(restoredCurrent.map { it.elevationMeters }).containsExactly(0.0, 0.0, 0.0, 0.0, 0.0)
    }

    @Test
    fun restoringArchiveWithOffGlobePausePointCountsTheHikeUnreadableAndLeavesItForAGoodBackup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val intactRoute = fivePointRouteWithPause().map(ArchivedRoutePoint::from)
        val damagedRoute = intactRoute.mapIndexed { index, point ->
            if (index == 2) point.copy(latitude = 91.0) else point
        }
        // The carried kilometer after the break must never be counted as walked.
        val carriedLeg = ArchivedRoutePoint(0.0192, 0.0, boundary = RouteBoundary.PAUSED)
        val archivedHike = ArchivedHike(
            id = "received-off-globe-pause",
            title = "Paused Hike",
            distanceMeters = 33.36,
            dateEpochMillis = 1_780_000_000_000L,
            route = damagedRoute + carriedLeg,
            routeEdit = null
        )
        fileIo.documents[DAMAGED_URI] = archiveOf(archivedHike)
        fileIo.documents[BACKUP_URI] = archiveOf(archivedHike.copy(route = intactRoute + carriedLeg))

        val fresh = newPhone(dispatcher)
        assertThat(fresh.backup.restore(DAMAGED_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 0, alreadyPresentCount = 0, unreadableCount = 1)
        )
        assertThat(fresh.db.hikeDao().getHikeById(archivedHike.id)).isNull()

        assertThat(fresh.backup.restore(BACKUP_URI)).isEqualTo(
            LibraryBackupOutcome.Restored(restoredHikeCount = 1, alreadyPresentCount = 0, unreadableCount = 0)
        )
        val restoredHike = fresh.db.hikeDao().getHikeById(archivedHike.id)!!
        val restoredRoute = RouteBlobCodec.decodeChunks(
            fresh.db.hikeDao().getRouteChunks(archivedHike.id).map { it.chunkBlob }
        )
        assertThat(restoredHike.routePointCount).isEqualTo(6)
        assertThat(restoredHike.distanceMeters).isEqualTo(33.36)
        assertThat(restoredRoute.map { it.boundary })
            .containsExactly(null, null, RouteBoundary.PAUSED, null, null, RouteBoundary.PAUSED)
            .inOrder()
    }

    private fun archiveOf(vararg hikes: ArchivedHike): ByteArray = ByteArrayOutputStream().apply {
        LibraryArchiveWriter(this).use { writer ->
            writer.writeManifest(LibraryArchiveManifest(createdAtEpochMillis = 0L, hikeCount = hikes.size))
            hikes.forEach { hike -> writer.writeHike(hike) { null } }
            writer.writeCompletion()
        }
    }.toByteArray()

    /**
     * Fixes north along [longitude], by default four that lose the signal for 667 m, as Stop saves
     * them with a straight trail at 12.83100° E downloaded: near it the line moves onto the trail.
     */
    private fun recordingBesideTrail(
        longitude: Double,
        latitudes: List<Double> = listOf(47.71800, 47.71820, 47.72420, 47.72440)
    ): PreparedRecording {
        val points = latitudes.mapIndexed { index, latitude ->
            RecordingPoint(latitude, longitude, STARTED_AT_MILLIS + index * 200_000L, horizontalAccuracyMeters = 5.0)
        }
        val graph = TrailGraph(
            nodes = listOf(TrailGraphNode(1, 47.71700, 12.83100), TrailGraphNode(2, 47.72500, 12.83100)),
            edges = listOf(TrailGraphEdge(TrailGraphEdgeId(10, 0), fromNodeId = 1, toNodeId = 2, lengthMeters = 889.6))
        )
        val result = RecordingPreparation.prepareForSave(points, STARTED_AT_MILLIS, graph)
        return (result as RecordingPreparationResult.Success).prepared
    }

    private suspend fun saveRecording(
        phone: BackupTestPhone,
        id: String,
        prepared: PreparedRecording,
        customName: String? = null
    ) {
        phone.repository.createOrClaimRecordingDraft(HikeId(id), STARTED_AT_MILLIS, "Test Hike").getOrThrow()
        phone.repository.finalizeRecordingDraft(
            hikeId = HikeId(id),
            title = "Test Hike",
            customName = customName,
            startedAtEpochMillis = STARTED_AT_MILLIS,
            endedAtEpochMillis = STARTED_AT_MILLIS + 600_000L,
            prepared = prepared
        ).getOrThrow()
    }

    private suspend fun BackupTestPhone.forgetRawPointCount(id: String) {
        db.hikeDao().updateHike(db.hikeDao().getHikeById(id)!!.copy(rawRoutePointCount = null))
    }

    private fun fivePointRouteWithPause(): List<RouteCoordinate> = listOf(
        RouteCoordinate(0.0, 0.0),
        RouteCoordinate(0.0001, 0.0),
        RouteCoordinate(0.0100, 0.0, boundary = RouteBoundary.PAUSED),
        RouteCoordinate(0.0101, 0.0),
        RouteCoordinate(0.0102, 0.0)
    )

    private fun finishedHikeEntity(
        id: String,
        distanceMeters: Double,
        routePointCount: Int,
        routeEditJson: String? = null,
        rawRoutePointCount: Int? = null
    ) = HikeEntity(
        id = id,
        title = "Test Hike",
        customName = null,
        distanceMeters = distanceMeters,
        durationSeconds = null,
        dateEpochMillis = 1_780_000_000_000L,
        tintHex = RouteTint.DEFAULT_HEX,
        routeWidthDp = 4.0,
        routeLinePatternId = RouteLinePattern.Default.id,
        routeBorderHex = RouteBorder.NONE_HEX,
        isRecording = false,
        autoFollowEnabled = true,
        trackDescription = null,
        author = null,
        keywords = null,
        routePointCount = routePointCount,
        routeEditJson = routeEditJson,
        rawRoutePointCount = rawRoutePointCount
    )

    private fun TestScope.newPhone(dispatcher: CoroutineDispatcher): BackupTestPhone =
        BackupTestPhone(context, dispatcher, fileIo, backgroundScope, LibraryStorage.Durable).also(phones::add)

    private companion object {
        const val BACKUP_URI = "content://picked/backup.zip"
        const val FIRST_BACKUP_URI = "content://picked/first.zip"
        const val DAMAGED_URI = "content://picked/damaged.zip"
        const val STARTED_AT_MILLIS = 1_780_000_000_000L
        val UNREADABLE_TEST_HIKE = LibraryBackupOutcome.Failed(
            LibraryBackupOperation.BACK_UP,
            LibraryBackupFailure.UNREADABLE_ROUTE,
            hikeTitle = "Test Hike"
        )
    }
}
