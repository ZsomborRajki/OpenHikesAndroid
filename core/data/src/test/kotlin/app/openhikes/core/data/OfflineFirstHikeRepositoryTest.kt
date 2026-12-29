package app.openhikes.core.data

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeLocalStateDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class OfflineFirstHikeRepositoryTest {
    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase

    @Before
    fun setUp() {
        portableDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenHikesDatabase::class.java
        ).allowMainThreadQueries().build()
        localDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            OpenHikesLocalDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
    }

    @Test
    fun importsExportsRenamesStylesAndDeletesHikesAndHonorsLaunchOverrides() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val launchConfigHolder = LaunchConfigHolder(
            LaunchConfig(importedGpxFixtureName = TestFixtures.THUMSEE_LOOP_FAST_NAME)
        )
        val fileIo = TestPhotoFileIo()
        val repo = createRepository(launchConfigHolder, dispatcher, photoFileIo = fileIo)

        val seededId = repo.seedFixtureIfConfigured()!!
        assertThat(repo.seedFixtureIfConfigured()).isNull() // idempotent once seeded
        val summary = repo.hikes.first().single()
        assertThat(summary.id).isEqualTo(seededId)
        assertThat(summary.displayTitle).isEqualTo(TestFixtures.THUMSEE_LOOP_FAST_TITLE)
        assertThat(repo.observeLocalState(seededId).first()).isNotNull()

        repo.renameHike(seededId, "Morning Thumsee")
        assertThat(repo.observeHike(seededId).first()?.displayTitle).isEqualTo("Morning Thumsee")

        repo.updateRouteStyle(
            seededId,
            RouteStyleUpdate("#D85A17", RouteBorder.WHITE_HEX, 5.5, RouteLinePattern.DASHED)
        )
        val updatedMapRoute = checkNotNull(repo.observeMapRoute(seededId).first())
        assertThat(updatedMapRoute.tintHex).isEqualTo("#D85A17")
        assertThat(updatedMapRoute.linePattern).isEqualTo(RouteLinePattern.DASHED)

        assertThat(repo.saveGpx(seededId, fileIo, "content://exports/thumsee.gpx")).contains("Morning Thumsee")

        launchConfigHolder.mergeWith { it.copy(refusesHikeDeletion = true) }
        assertThat(repo.deleteHike(seededId).isFailure).isTrue()
        assertThat(repo.hikes.first()).hasSize(1)

        launchConfigHolder.mergeWith { it.copy(refusesHikeDeletion = false) }
        assertThat(repo.deleteHike(seededId).isSuccess).isTrue()
        assertThat(repo.hikes.first()).isEmpty()
        assertThat(repo.observeLocalState(seededId).first()).isNull()
    }

    @Test
    fun genericallyTypedIncomingFileImportsOnlyWhenItsDisplayNameIsGpx() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gpx = TestFixtures.thumseeLoopFastGpxBytes()
        val downloadsGpx = "content://com.android.providers.downloads.documents/document/msf%3A1234"
        val downloadsPdf = "content://com.android.providers.downloads.documents/document/msf%3A5678"
        val repo = createRepository(
            LaunchConfigHolder(LaunchConfig.Production),
            dispatcher,
            documents = mapOf(
                downloadsGpx to GpxFilePayload(fileName = "weekend.GPX", bytes = gpx),
                downloadsPdf to GpxFilePayload(fileName = "ticket.pdf", bytes = gpx)
            )
        )

        val refused = repo.importIncomingGpxUri(downloadsPdf, requireGpxFileName = true)
        assertThat(refused).isEqualTo(GpxImportResult.Failure(GpxImportFailure.UNREADABLE))
        assertThat(repo.hikes.first()).isEmpty()

        val imported = repo.importIncomingGpxUri(downloadsGpx, requireGpxFileName = true)
        assertThat(imported).isInstanceOf(GpxImportResult.Success::class.java)
        assertThat(repo.hikes.first()).hasSize(1)
    }

    @Test
    fun simulatesFirstSaveFailureOnceAndHandlesUriImportErrors() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val launchConfigHolder = LaunchConfigHolder(LaunchConfig(failsFirstSave = true))
        val repo = createRepository(launchConfigHolder, dispatcher)

        val imported = (repo.importGpxUri("content://missing") as GpxImportResult.Failure)
        assertThat(imported.reason).isEqualTo(GpxImportFailure.UNREADABLE)

        val paused = (
            repo.importGpxBytes(TestFixtures.samplePausedGpxXml().encodeToByteArray(), "paused.gpx")
                as GpxImportResult.Success
            ).importedHikes.single()

        assertThat(repo.renameHike(paused.id, "First Fail").isFailure).isTrue()
        assertThat(repo.renameHike(paused.id, "Second Succeeds").isSuccess).isTrue()
        assertThat(repo.observeHike(paused.id).first()?.displayTitle).isEqualTo("Second Succeeds")
    }

    @Test
    fun aLibraryReadFailureWhileCheckingTheRecordingDraftIsReturnedToThePlaceEditor() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val failure = SQLiteException("Could not read the recording draft")
        val hikeDao = object : HikeDao by portableDb.hikeDao() {
            override suspend fun getHikeById(hikeId: String): HikeEntity? = throw failure
        }
        val repo = createRepository(
            LaunchConfigHolder(LaunchConfig.Production),
            dispatcher,
            hikeDao = hikeDao
        )

        val result = repo.editPlace(HikeId("hike"), "place", "Ridge", null, "", null)

        assertThat(result.exceptionOrNull()).isEqualTo(failure)
    }

    @Test
    fun sharingAHikeWritesItsGpxIntoTheShareCacheUnderItsExportName() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val launchConfigHolder = LaunchConfigHolder(
            LaunchConfig(importedGpxFixtureName = TestFixtures.THUMSEE_LOOP_FAST_NAME)
        )
        val repo = createRepository(launchConfigHolder, dispatcher)
        val hikeId = repo.seedFixtureIfConfigured()!!
        repo.renameHike(hikeId, "Thumsee & Back").getOrThrow()
        val hike = repo.observeHike(hikeId).first()!!

        val shared = repo.prepareShareFile(hikeId, HikeExportFormat.GPX).getOrThrow()

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val shareRoot = File(context.cacheDir, ShareFileStore.HIKES_DIR)
        assertThat(shared.file.parentFile?.parentFile).isEqualTo(shareRoot)
        assertThat(shared.displayName).isEqualTo(GpxExporter.fileName(hike))
        assertThat(shared.file.name).isEqualTo(shared.displayName)
        assertThat(shared.mimeType).isEqualTo("application/gpx+xml")
        assertThat(shared.file.readText()).isEqualTo(GpxExporter.exportXml(hike))
        assertThat(shared.exceedsGpxImportLimits).isFalse()
        assertThat(repo.prepareShareFile(HikeId("missing"), HikeExportFormat.GPX).isFailure).isTrue()
    }

    @Test
    fun damagedRoutesRefuseBothFileFormatsEvenWhenTheDamageHappensAfterThePickerOpens() = runTest {
        val fileIo = TestPhotoFileIo()
        val repo = createRepository(
            LaunchConfigHolder(LaunchConfig(importedGpxFixtureName = TestFixtures.THUMSEE_LOOP_FAST_NAME)),
            UnconfinedTestDispatcher(testScheduler),
            photoFileIo = fileIo
        )
        val id = repo.seedFixtureIfConfigured()!!
        val dao = portableDb.hikeDao()
        val hike = dao.getHikeById(id.value)!!
        repo.addPickedPhoto(id, createSizedJpeg(16, 16)).getOrThrow()
        repo.prepareHikeArchiveFileName(id).getOrThrow()
        val points = repo.observeHike(id).first()!!.route.take(5)
        val blob = RouteBlobCodec.encode(points)
        val chunks = RouteBlobCodec.encodeChunked(points, maxChunkBytes = 32)
            .mapIndexed { index, bytes -> HikeRouteChunkEntity(id.value, index, bytes) }
        val damaged = listOf(
            emptyList(),
            listOf(HikeRouteChunkEntity(id.value, 0, blob.copyOf(blob.size - 1))),
            chunks.filter { it.chunkIndex != 1 },
            chunks.dropLast(1),
            chunks.map { it.copy(chunkIndex = it.chunkIndex + 1) },
            listOf(HikeRouteChunkEntity(id.value, 0, RouteBlobCodec.encode(points.dropLast(1))))
        )
        val request = "11111111-1111-1111-1111-111111111111"
        val existing = "content://picked/existing.zip"
        val original = byteArrayOf(1, 2, 3)
        fileIo.writtenArchiveByUri[existing] = original
        for (broken in damaged) {
            dao.replaceHikeWithRoute(hike.copy(routePointCount = points.size), broken)
            val attempts = listOf(
                repo.prepareGpxSave(id, request),
                repo.prepareHikeArchiveFileName(id),
                repo.prepareShareFile(id, HikeExportFormat.GPX),
                repo.prepareShareFile(id, HikeExportFormat.PHOTO_ARCHIVE),
                repo.exportHikeArchiveToUri(id, existing)
            )
            attempts.forEach { assertThat(it.exceptionOrNull()).isInstanceOf(HikeExportReadException::class.java) }
            assertThat(fileIo.writtenArchiveByUri[existing]).isEqualTo(original)
        }
        val empty = "content://picked/empty.zip"
        assertThat(repo.exportHikeArchiveToUri(id, empty).isFailure).isTrue()
        assertThat(fileIo.deletedUris).containsExactly(empty)

        dao.replaceHikeWithRoute(hike.copy(routePointCount = 0, distanceMeters = 0.0), emptyList())
        repo.prepareGpxSave(id, request).getOrThrow()
        repo.discardPreparedGpxSave(request)
        repo.prepareHikeArchiveFileName(id).getOrThrow()
    }

    @Test
    fun importsLarge80000PointGpxAndReadsMapRouteAndDetailWithoutCursorWindowFailure() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfigHolder(LaunchConfig()), dispatcher)
        val gpxBytes = buildLargeGpxBytes(pointCount = 80_000)

        val result = repo.importGpxBytes(gpxBytes, "long-alpine.gpx") as GpxImportResult.Success
        val importedSummary = result.importedHikes.single()
        assertThat(importedSummary.routePointCount).isEqualTo(80_000)

        val mapRoute = checkNotNull(repo.observeMapRoute(importedSummary.id).first())
        assertThat(mapRoute.hikeId).isEqualTo(importedSummary.id)
        assertThat(mapRoute.route).hasSize(80_000)

        val detailHike = repo.observeHike(importedSummary.id).first()!!
        assertThat(detailHike.route).hasSize(80_000)
        assertThat(detailHike.route.first().elevationMeters).isNotNull()
        assertThat(detailHike.route.first().timestampEpochMillis).isNotNull()
    }

    @Test
    fun keepsPortableImportAuthoritativeAndRepairsMissingLocalStateAfterLocalUpsertFailure() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val failingLocalDao = FailingUpsertLocalStateDao(localDb.hikeLocalStateDao())
        val repo = createRepository(
            launchConfigHolder = LaunchConfigHolder(LaunchConfig()),
            dispatcher = dispatcher,
            localStateDao = failingLocalDao
        )

        failingLocalDao.failUpsert = true
        val gpxBytes = TestFixtures.thumseeLoopFastGpxBytes()
        val firstResult = repo.importGpxBytes(gpxBytes, "thumsee.gpx") as GpxImportResult.Success
        val firstSummary = firstResult.importedHikes.single()
        val expectedClimb = firstSummary.climbMeters
        val expectedDescent = firstSummary.descentMeters
        assertThat(expectedClimb).isGreaterThan(0.0)

        // Even while local DB upserts are failing, library query does not crash and repairs in-memory view.
        val summaryWhileLocalFailing = repo.hikes.first().single()
        assertThat(summaryWhileLocalFailing.climbMeters).isWithin(0.01).of(expectedClimb!!)
        assertThat(summaryWhileLocalFailing.descentMeters).isWithin(0.01).of(expectedDescent!!)
        assertThat(localDb.hikeLocalStateDao().getByHikeId(firstSummary.id.value)).isNull()

        // Once local storage recovers, library observation repairs and persists missing local state.
        failingLocalDao.failUpsert = false
        val repairedSummary = repo.hikes.first().single()
        assertThat(repairedSummary.climbMeters).isWithin(0.01).of(expectedClimb)
        val persistedLocal = localDb.hikeLocalStateDao().getByHikeId(firstSummary.id.value)
        assertThat(persistedLocal).isNotNull()
        assertThat(persistedLocal!!.climbMeters).isWithin(0.01).of(expectedClimb)

        // Direct detail local-state observation also repairs a wiped local row cleanly.
        localDb.hikeLocalStateDao().deleteByHikeId(firstSummary.id.value)
        assertThat(localDb.hikeLocalStateDao().getByHikeId(firstSummary.id.value)).isNull()
        val observedRepaired = repo.observeLocalState(firstSummary.id).first()!!
        assertThat(observedRepaired.climbMeters).isWithin(0.01).of(expectedClimb)
        assertThat(localDb.hikeLocalStateDao().getByHikeId(firstSummary.id.value)).isNotNull()
    }

    @Test
    fun managesRecordingDraftsEnforcesPositiveOwnershipAndPreservesDraftOnFailedFinalize() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val launchConfigHolder = LaunchConfigHolder(LaunchConfig(failsFirstSave = true))
        val repo = createRepository(launchConfigHolder, dispatcher)

        val ownedDraftId = HikeId("draft-owned")
        val foreignDraftId = HikeId("draft-foreign")

        // Create owned draft & unowned foreign draft (e.g. synced without local ownership)
        assertThat(repo.createOrClaimRecordingDraft(ownedDraftId, 10_000L, "Morning Hike").isSuccess).isTrue()
        assertThat(repo.createOrClaimRecordingDraft(foreignDraftId, 11_000L, "Foreign Draft").isSuccess).isTrue()
        localDb.hikeLocalStateDao().deleteByHikeId(foreignDraftId.value)

        // Drafts remain hidden from library listing and have no route for the map
        assertThat(repo.hikes.first()).isEmpty()
        assertThat(repo.observeMapRoute(ownedDraftId).first()).isNull()

        // Sweep deletes only owned orphan and leaves foreign unowned draft untouched
        val activeId = HikeId("draft-active")
        assertThat(repo.createOrClaimRecordingDraft(activeId, 12_000L, "Active Draft").isSuccess).isTrue()
        val swept = repo.deleteOwnedOrphanedRecordingDrafts(exceptHikeId = activeId).getOrThrow()
        assertThat(swept).isEqualTo(1)
        assertThat(repo.observeHike(ownedDraftId).first()).isNull()
        assertThat(repo.observeHike(foreignDraftId).first()?.isRecording).isTrue()

        // Failed finalize preserves active recording draft & inserts no walks
        val prepared = PreparedRecording(
            route = listOf(
                RouteCoordinate(47.7180, 12.8310, elevationMeters = 520.0, timestampEpochMillis = 12_000L),
                RouteCoordinate(47.7190, 12.8310, elevationMeters = 535.0, timestampEpochMillis = 22_000L)
            ),
            distanceMeters = 111.0,
            routeLengthMeters = 111.0,
            recordedSeconds = 10.0,
            elevationGainMeters = 15.0,
            elevationLossMeters = 0.0,
            startedAtEpochMillis = 12_000L
        )
        assertThat(
            repo.finalizeRecordingDraft(activeId, "Morning Hike", "Summit Day", 12_000L, 22_000L, prepared).isFailure
        ).isTrue()
        assertThat(repo.observeHike(activeId).first()?.isRecording).isTrue()
        assertThat(portableDb.hikeWalkDao().getByHikeId(activeId.value)).isEmpty()

        // Retry succeeds, publishes to library + map, clears local draft ownership, and persists HikeWalk
        val finalized = repo.finalizeRecordingDraft(
            activeId,
            "Morning Hike",
            "Summit Day",
            12_000L,
            22_000L,
            prepared
        ).getOrThrow()
        assertThat(finalized.generation).isEqualTo(repo.hikeGeneration(activeId))
        assertThat(finalized.hike.isRecording).isFalse()
        assertThat(finalized.hike.displayTitle).isEqualTo("Summit Day")
        assertThat(repo.hikes.first().map { it.id }).containsExactly(activeId)
        assertThat(repo.observeMapRoute(activeId).first()?.route).isEqualTo(prepared.route)
        assertThat(repo.observeLocalState(activeId).first()?.ownsRecordingDraft).isFalse()
        assertThat(portableDb.hikeWalkDao().getByHikeId(activeId.value)).hasSize(1)
    }

    @Test
    fun retryAfterARecordingCommittedCannotClaimTheGenerationOfItsReplacement() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val local = localDb.hikeLocalStateDao()
        var failRead = false
        val failing = object : HikeLocalStateDao by local {
            override suspend fun getByHikeId(hikeId: String): HikeLocalStateEntity? {
                if (failRead) {
                    failRead = false
                    throw SQLiteException("Local state unavailable after commit")
                }
                return local.getByHikeId(hikeId)
            }
        }
        val config = LaunchConfigHolder(LaunchConfig.Production)
        val repo = createRepository(config, dispatcher, localStateDao = failing)
        val id = HikeId("after-commit")
        val prepared = preparedRecording()
        suspend fun save() = repo.finalizeRecordingDraft(id, "Recorded", null, 12_000L, 22_000L, prepared)

        repo.createOrClaimRecordingDraft(id, 12_000L, "Recorded").getOrThrow()
        val claimed = checkNotNull(local.getByHikeId(id.value)).copy(
            listOrder = 7,
            descentMeters = 42.0,
            autoSavedTileKeysJson = "[1]",
            walkInProgressJson = "checkpoint"
        )
        local.upsert(claimed)
        failRead = true
        val committed = checkNotNull(save().getOrThrow().generation)
        // Finalization never needed a read. The first one still fails, then the saved row is intact.
        val failure = runCatching { failing.getByHikeId(id.value) }.exceptionOrNull()
        assertThat(failure).isInstanceOf(SQLiteException::class.java)
        assertThat(failing.getByHikeId(id.value)).isEqualTo(
            claimed.copy(
                ownsRecordingDraft = false,
                climbMeters = prepared.elevationGainMeters,
                descentMeters = prepared.elevationLossMeters,
                elevationRouteRevision = RouteElevationRevision.of(prepared.route)
            )
        )
        assertThat(repo.observeHike(id).first()?.isRecording).isFalse()
        assertThat(repo.hikeGeneration(id)).isEqualTo(committed)
        repo.deleteHike(id).getOrThrow()

        assertThat(save().getOrThrow().generation).isEqualTo(committed)
        assertThat(repo.hikeGeneration(id)).isNull()
        assertThat(portableDb.hikeDao().getHikeById(id.value)).isNull()
        assertThat(portableDb.hikeWalkDao().getByHikeId(id.value)).isEmpty()
        assertThat(local.getByHikeId(id.value)).isNull()

        checkNotNull(repo.saveWatchWalk(id, "Restored", 12_000L, 22_000L, prepared).getOrThrow())
        val restored = checkNotNull(repo.hikeGeneration(id))
        assertThat(restored).isNotEqualTo(committed)

        assertThat(save().getOrThrow().generation).isEqualTo(committed)
        assertThat(repo.observeHike(id).first()?.displayTitle).isEqualTo("Restored")
        assertThat(portableDb.hikeWalkDao().getByHikeId(id.value)).hasSize(1)
        val reopened = createRepository(config, dispatcher)
        val unrelated = reopened.finalizeRecordingDraft(id, "Recorded", null, 12_000L, 22_000L, prepared)
        assertThat(unrelated.getOrThrow().generation).isNull()
    }

    @Test
    fun aRestoreDuringRecoveryEncodingKeepsItsOwnLineWalkAndLocalMetrics() = restoreDuringEncoding(confirmed = false)

    @Test
    fun aRestoreDuringRetryEncodingKeepsItsOwnLineWalkAndLocalMetrics() = restoreDuringEncoding(confirmed = true)

    private fun restoreDuringEncoding(confirmed: Boolean) = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val encode = CompletableDeferred<Runnable>()
        val held = object : CoroutineDispatcher() {
            var paused = false

            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (paused) check(encode.complete(block)) else block.run()
            }
        }
        val config = LaunchConfigHolder(LaunchConfig.Production)
        val commits = TrailRouteCommits()
        val recovery = createRepository(config, dispatcher, defaultDispatcher = held, routeCommits = commits)
        val library = createRepository(config, dispatcher, routeCommits = commits)
        val id = HikeId("recovered")
        val prepared = preparedRecording()
        suspend fun save() = recovery.finalizeRecordingDraft(id, "Recorded", null, 12_000L, 22_000L, prepared)
        val expected = if (confirmed) {
            val generation = checkNotNull(save().getOrThrow().generation)
            library.deleteHike(id).getOrThrow()
            generation
        } else {
            null
        }
        held.paused = true
        val pending = async { save() }
        val resume = encode.await()
        val replacement = prepared.copy(route = prepared.route.reversed(), elevationGainMeters = 40.0)
        checkNotNull(library.saveWatchWalk(id, "Restored", 12_000L, 22_000L, replacement).getOrThrow())
        val walk = portableDb.hikeWalkDao().getByHikeId(id.value).single()
        val metrics = checkNotNull(localDb.hikeLocalStateDao().getByHikeId(id.value))
        resume.run()
        assertThat(pending.await().getOrThrow().generation).isEqualTo(expected)
        val restored = checkNotNull(library.observeHike(id).first())
        assertThat(restored.displayTitle).isEqualTo("Restored")
        assertThat(restored.route).isEqualTo(replacement.route)
        assertThat(commits.matches(id, TrailWalkRecord.routeRevision(replacement.route))).isTrue()
        assertThat(portableDb.hikeWalkDao().getByHikeId(id.value)).containsExactly(walk)
        assertThat(localDb.hikeLocalStateDao().getByHikeId(id.value)).isEqualTo(metrics)
    }

    @Test
    fun recoveryWithNoDraftSavesOnceAndAColdRetryDoesNotClaimItsGeneration() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val config = LaunchConfigHolder(LaunchConfig.Production)
        val repo = createRepository(config, dispatcher)
        val id = HikeId("temporary")
        val prepared = preparedRecording()
        suspend fun HikeRepository.save() =
            finalizeRecordingDraft(id, "Recorded", null, 12_000L, 22_000L, prepared).getOrThrow()

        val committed = checkNotNull(repo.save().generation)
        val walk = portableDb.hikeWalkDao().getByHikeId(id.value).single()
        repo.renameHike(id, "Renamed").getOrThrow()
        val repeated = repo.save()
        assertThat(repeated.generation).isEqualTo(committed)
        assertThat(repeated.hike.displayTitle).isEqualTo("Renamed")
        assertThat(createRepository(config, dispatcher).save().generation).isNull()
        assertThat(repo.observeHike(id).first()?.route).isEqualTo(prepared.route)
        assertThat(portableDb.hikeWalkDao().getByHikeId(id.value)).containsExactly(walk)
    }

    @Test
    fun roomConstraintFailureOnWalkInsertReturnsFailureAndLeavesDraftRetryable() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfigHolder(LaunchConfig.Production), dispatcher)
        val activeId = HikeId("draft-walk-constraint")
        assertThat(repo.createOrClaimRecordingDraft(activeId, 12_000L, "Ridge Trial").isSuccess).isTrue()

        val prepared = PreparedRecording(
            route = listOf(
                RouteCoordinate(47.71842, 12.83177, 533.0, 12_000L),
                RouteCoordinate(47.71910, 12.83080, 548.0, 22_000L)
            ),
            distanceMeters = 95.0,
            routeLengthMeters = 95.0,
            recordedSeconds = 10.0,
            elevationGainMeters = 15.0,
            elevationLossMeters = null,
            startedAtEpochMillis = 12_000L
        )

        portableDb.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER block_walk_insert BEFORE INSERT ON hike_walks " +
                "BEGIN SELECT RAISE(ABORT, 'forced walk failure'); END;"
        )
        val failed = repo.finalizeRecordingDraft(activeId, "Ridge Trial", null, 12_000L, 22_000L, prepared)
        assertThat(failed.isFailure).isTrue()
        assertThat(failed.exceptionOrNull()).isInstanceOf(SQLiteConstraintException::class.java)
        assertThat(repo.observeHike(activeId).first()?.isRecording).isTrue()
        assertThat(repo.hikes.first()).isEmpty()

        portableDb.openHelper.writableDatabase.execSQL("DROP TRIGGER block_walk_insert")
        val retried = repo.finalizeRecordingDraft(activeId, "Ridge Trial", null, 12_000L, 22_000L, prepared)
        assertThat(retried.isSuccess).isTrue()
        assertThat(repo.hikes.first().map { it.id }).containsExactly(activeId)
        assertThat(portableDb.hikeWalkDao().getByHikeId(activeId.value)).hasSize(1)
    }

    private fun preparedRecording() = PreparedRecording(
        route = listOf(RouteCoordinate(44.0, 7.0), RouteCoordinate(44.001, 7.0)),
        distanceMeters = 111.0,
        routeLengthMeters = 111.0,
        recordedSeconds = 10.0,
        elevationGainMeters = 5.0,
        elevationLossMeters = null,
        startedAtEpochMillis = 12_000L
    )

    private fun createRepository(
        launchConfigHolder: LaunchConfigHolder,
        dispatcher: CoroutineDispatcher,
        localStateDao: HikeLocalStateDao = localDb.hikeLocalStateDao(),
        documents: Map<String, GpxFilePayload> = emptyMap(),
        hikeDao: HikeDao = portableDb.hikeDao(),
        photoFileIo: PhotoFileIo = TestPhotoFileIo(),
        defaultDispatcher: CoroutineDispatcher = dispatcher,
        routeCommits: TrailRouteCommits = TrailRouteCommits()
    ): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val (_, photoStore) = createTestPhotoStore(dispatcher, context)
        return OfflineFirstHikeRepository(
            context = context,
            database = portableDb,
            hikeDao = hikeDao,
            trailPointDao = portableDb.trailPointDao(),
            hikePhotoDao = portableDb.hikePhotoDao(),
            hikeWalkDao = portableDb.hikeWalkDao(),
            hikeLocalStateDao = localStateDao,
            photoStore = photoStore,
            photoLibraryMirror = TestPhotoLibraryMirror(),
            photoFileIo = photoFileIo,
            commonsPhotoSource = FakeCommonsPhotoSource(),
            communityStagingManager = createTestStagingManager(dispatcher),
            gpxFileSource = object : GpxFileSource {
                override suspend fun read(uriString: String): GpxFilePayload? = documents[uriString]
            },
            bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? =
                    if (fixtureName == TestFixtures.THUMSEE_LOOP_FAST_NAME) {
                        "${TestFixtures.THUMSEE_LOOP_FAST_NAME}.gpx" to TestFixtures.thumseeLoopFastGpxBytes()
                    } else {
                        null
                    }
            },
            launchConfigHolder = launchConfigHolder,
            clock = TestClock(),
            ioDispatcher = dispatcher,
            defaultDispatcher = defaultDispatcher,
            routeCommits = routeCommits
        )
    }

    private fun buildLargeGpxBytes(pointCount: Int): ByteArray {
        val sb = StringBuilder(pointCount * 96 + 256)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("  <trk><name>Long Alpine</name><trkseg>\n")
        for (i in 0 until pointCount) {
            val lat = 47.0 + i * 0.00001
            val ele = 500.0 + (i % 300) * 0.5
            val totalSeconds = i
            val sec = totalSeconds % 60
            val min = (totalSeconds / 60) % 60
            val hour = (totalSeconds / 3600) % 24
            val day = 1 + (totalSeconds / 86400)
            sb.append(
                String.format(
                    Locale.US,
                    "    <trkpt lat=\"%.6f\" lon=\"12.800000\"><ele>%.1f</ele>" +
                        "<time>2026-01-%02dT%02d:%02d:%02dZ</time></trkpt>\n",
                    lat,
                    ele,
                    day,
                    hour,
                    min,
                    sec
                )
            )
        }
        sb.append("  </trkseg></trk>\n</gpx>\n")
        return sb.toString().encodeToByteArray()
    }

    private class FailingUpsertLocalStateDao(private val delegate: HikeLocalStateDao) :
        HikeLocalStateDao by delegate {
        var failUpsert: Boolean = false

        override suspend fun upsert(entity: HikeLocalStateEntity) {
            if (failUpsert) {
                throw SQLiteException("Simulated local DB write failure")
            }
            delegate.upsert(entity)
        }

        override suspend fun insertIgnore(entity: HikeLocalStateEntity): Long {
            if (failUpsert) {
                throw SQLiteException("Simulated local DB write failure")
            }
            return delegate.insertIgnore(entity)
        }

        override suspend fun updateElevationMetrics(
            hikeId: String,
            climbMeters: Double?,
            descentMeters: Double?,
            elevationRouteRevision: String?
        ): Int {
            if (failUpsert) {
                throw SQLiteException("Simulated local DB write failure")
            }
            return delegate.updateElevationMetrics(hikeId, climbMeters, descentMeters, elevationRouteRevision)
        }

        override suspend fun updateListOrder(hikeId: String, listOrder: Int?): Int {
            if (failUpsert) {
                throw SQLiteException("Simulated local DB write failure")
            }
            return delegate.updateListOrder(hikeId, listOrder)
        }
    }
}
