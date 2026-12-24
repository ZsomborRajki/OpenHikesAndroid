package app.openhikes.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LibraryLineOutline
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteHeightSamples
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteStyleUpdate
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.FakeCommonsPhotoSource
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LibraryMetricsStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var portableDb: OpenHikesDatabase
    private lateinit var localDb: OpenHikesLocalDatabase
    private val utc = ZoneOffset.UTC

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        portableDb = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        localDb = Room.inMemoryDatabaseBuilder(context, OpenHikesLocalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        portableDb.close()
        localDb.close()
    }

    @Test
    fun customOrderPreservesUnrelatedLocalStateAndClearRestoresNullPositions() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig.Production, dispatcher)

        val h1 = repo.saveDrawnTrail("Trail A", 3_000.0, climbingRoute(), 1_760_000_000_000L).getOrThrow()
        val h2 = repo.saveDrawnTrail("Trail B", 5_000.0, climbingRoute(), 1_760_100_000_000L).getOrThrow()
        val beforeLocal = localDb.hikeLocalStateDao().getByHikeId(h1.id.value)!!
        localDb.hikeLocalStateDao().upsert(beforeLocal.copy(autoSavedTileKeysJson = "[\"12/1/2\"]"))

        assertThat(repo.saveCustomHikeOrder(listOf(h1.id, h2.id)).isSuccess).isTrue()

        val summaries = repo.hikes.first().associateBy { it.id }
        assertThat(summaries[h1.id]?.listOrder).isEqualTo(0)
        assertThat(summaries[h2.id]?.listOrder).isEqualTo(1)
        val afterLocal = localDb.hikeLocalStateDao().getByHikeId(h1.id.value)!!
        assertThat(afterLocal.climbMeters).isEqualTo(beforeLocal.climbMeters)
        assertThat(afterLocal.autoSavedTileKeysJson).isEqualTo("[\"12/1/2\"]")

        assertThat(repo.clearCustomHikeOrder().isSuccess).isTrue()
        assertThat(repo.hikes.first().all { it.listOrder == null }).isTrue()
    }

    @Test
    fun validateElevationMetricsRepairsStaleFiguresAndClearsObsoleteOnes() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig.Production, dispatcher)

        val flatNoHeightRoute = listOf(
            RouteCoordinate(47.700, 12.800),
            RouteCoordinate(47.710, 12.800)
        )
        val climbed = repo.saveDrawnTrail("Mountain", 4_000.0, climbingRoute(), 1_760_000_000_000L).getOrThrow()
        val flat = repo.saveDrawnTrail("Flat", 1_000.0, flatNoHeightRoute, 1_760_100_000_000L).getOrThrow()

        // Corrupt cached local state to simulate stale cache from an older route.
        localDb.hikeLocalStateDao().upsert(
            HikeLocalStateEntity(
                hikeId = climbed.id.value,
                listOrder = 2,
                climbMeters = 5.0,
                descentMeters = 5.0,
                elevationRouteRevision = "stale-rev",
                ownsRecordingDraft = false,
                autoSavedTileKeysJson = "[]"
            )
        )
        localDb.hikeLocalStateDao().upsert(
            HikeLocalStateEntity(
                hikeId = flat.id.value,
                listOrder = null,
                climbMeters = 999.0,
                descentMeters = 999.0,
                elevationRouteRevision = "stale-rev",
                ownsRecordingDraft = false,
                autoSavedTileKeysJson = "[]"
            )
        )

        val changed = repo.validateElevationMetrics(listOf(climbed.id, flat.id)).getOrThrow()
        assertThat(changed).isTrue()

        val climbedLocal = localDb.hikeLocalStateDao().getByHikeId(climbed.id.value)!!
        assertThat(climbedLocal.climbMeters).isWithin(1.0).of(400.0)
        assertThat(climbedLocal.listOrder).isEqualTo(2)

        val flatLocal = localDb.hikeLocalStateDao().getByHikeId(flat.id.value)!!
        assertThat(flatLocal.climbMeters).isNull()
        assertThat(flatLocal.descentMeters).isNull()

        // Second validation is a no-op once revisions match.
        assertThat(repo.validateElevationMetrics(listOf(climbed.id, flat.id)).getOrThrow()).isFalse()
    }

    @Test
    fun validateElevationMetricsPreservesConcurrentWalkCheckpointsAndTileClaims() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val baseDao = localDb.hikeLocalStateDao()
        val setupRepo = createRepository(LaunchConfig.Production, dispatcher)
        val climbed = setupRepo.saveDrawnTrail("Mountain", 4_000.0, climbingRoute(), 1_760_000_000_000L).getOrThrow()
        val missingRow = setupRepo.saveDrawnTrail("Peak", 4_000.0, climbingRoute(), 1_760_100_000_000L).getOrThrow()

        baseDao.upsert(staleLocalRow(climbed.id.value, listOrder = 1))
        baseDao.deleteByHikeId(missingRow.id.value)

        val interleavedDao = InterleavingLocalStateDao(baseDao) { readId ->
            when (readId) {
                climbed.id.value -> baseDao.upsert(
                    staleLocalRow(climbed.id.value, 4, """["z12/1/2"]""", """{"walk":"live-checkpoint"}""")
                )
                missingRow.id.value -> baseDao.upsert(
                    staleLocalRow(missingRow.id.value, 0, """["z12/3/4"]""", """{"walk":"concurrent-new-row"}""")
                )
            }
        }
        val racingRepo = createRepository(LaunchConfig.Production, dispatcher, localStateDao = interleavedDao)
        assertThat(racingRepo.validateElevationMetrics(listOf(climbed.id, missingRow.id)).getOrThrow()).isTrue()

        val updatedExisting = baseDao.getByHikeId(climbed.id.value)!!
        assertThat(updatedExisting.climbMeters).isWithin(1.0).of(400.0)
        assertThat(updatedExisting.listOrder).isEqualTo(4)
        assertThat(updatedExisting.autoSavedTileKeysJson).isEqualTo("""["z12/1/2"]""")
        assertThat(updatedExisting.walkInProgressJson).isEqualTo("""{"walk":"live-checkpoint"}""")

        val updatedNew = baseDao.getByHikeId(missingRow.id.value)!!
        assertThat(updatedNew.climbMeters).isWithin(1.0).of(400.0)
        assertThat(updatedNew.listOrder).isEqualTo(0)
        assertThat(updatedNew.autoSavedTileKeysJson).isEqualTo("""["z12/3/4"]""")
        assertThat(updatedNew.walkInProgressJson).isEqualTo("""{"walk":"concurrent-new-row"}""")
    }

    private fun staleLocalRow(
        hikeId: String,
        listOrder: Int?,
        tilesJson: String = "[]",
        walkJson: String? = null
    ): HikeLocalStateEntity = HikeLocalStateEntity(
        hikeId = hikeId,
        listOrder = listOrder,
        climbMeters = 5.0,
        descentMeters = 5.0,
        elevationRouteRevision = "stale",
        ownsRecordingDraft = false,
        autoSavedTileKeysJson = tilesJson,
        walkInProgressJson = walkJson
    )

    @Test
    fun computeLibraryTotalsAppliesDirectedWalkClimbSameGroundOverlapAndRedrawnTrailRules() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig.Production, dispatcher)
        val route = climbingRoute()
        val profile = RouteProfile.from(route)
        val totalDist = profile.totalDistanceMeters
        val halfDist = profile.distances[20]
        val walkStart = ZonedDateTime.of(2026, 5, 10, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        val currentRevision = TrailWalkRecord.routeRevision(route)

        val drawn = repo.saveDrawnTrail("Ridge", totalDist, route, walkStart - 86_400_000L).getOrThrow()
        // Walk 1: out and back over climbing half -> climbs 400 m once, 4 km walked, 2 km covered.
        finishSampleWalk(
            repo = repo,
            hikeId = drawn.id.value,
            walkId = "walk-1",
            startedAtMillis = walkStart,
            coverage = TrailWalkCoverage.fromStored(listOf(0.0, halfDist, halfDist, 0.0), halfDist),
            routeDistanceMeters = totalDist,
            routeRevision = currentRevision
        )
        // Walk 2: walked downhill only -> 0 climb.
        finishSampleWalk(
            repo = repo,
            hikeId = drawn.id.value,
            walkId = "walk-2",
            startedAtMillis = walkStart + 2 * 86_400_000L,
            coverage = TrailWalkCoverage.fromStored(listOf(totalDist, 0.0), totalDist),
            routeDistanceMeters = totalDist,
            routeRevision = currentRevision
        )
        // Walk 3: stale revision (trail redrawn) -> counts distance, withholds climb.
        finishSampleWalk(
            repo = repo,
            hikeId = drawn.id.value,
            walkId = "walk-3",
            startedAtMillis = walkStart + 4 * 86_400_000L,
            coverage = TrailWalkCoverage.fromStored(listOf(0.0, totalDist), totalDist),
            routeDistanceMeters = totalDist,
            routeRevision = "old-redrawn-revision"
        )
        // Clocked recording over walk1's hours in Zurich (different ground) leaves walk1 whole.
        val recDist = seedZurichRecording(repo, walkStart)

        val totals = repo.computeLibraryTotals(
            asOfEpochMillis = ZonedDateTime.of(2026, 6, 1, 0, 0, 0, 0, utc).toInstant().toEpochMilli(),
            zoneId = utc
        ).getOrThrow()

        assertThat(totals.thisYear.outings).isEqualTo(4)
        assertThat(totals.thisYear.trails).isEqualTo(2)
        assertThat(totals.allTime.outingsWithoutClimb).isEqualTo(1)
        assertThat(totals.thisYear.climbMeters).isWithin(2.0).of(500.0)
        assertThat(totals.thisYear.distanceMeters).isWithin(5.0).of(halfDist + totalDist + totalDist + recDist)
        assertThat(repo.hikes.first().first { it.id == drawn.id }.walkCount).isEqualTo(3)
    }

    @Test
    fun highestIsWhatTheWalksReachedAndFollowsHeightsThatArriveLater() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig.Production, dispatcher)
        val bare = climbingRoute().map { it.copy(elevationMeters = null) }
        val profile = RouteProfile.from(bare)
        val walkStart = ZonedDateTime.of(2026, 5, 10, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        val asOf = ZonedDateTime.of(2026, 6, 1, 0, 0, 0, 0, utc).toInstant().toEpochMilli()
        val revision = TrailWalkRecord.routeRevision(bare)
        val ridge = repo.saveDrawnTrail("Ridge", profile.totalDistanceMeters, bare, walkStart - 86_400_000L)
            .getOrThrow()
        seedZurichRecording(repo, walkStart)
        suspend fun highest() = repo.computeLibraryTotals(asOfEpochMillis = asOf, zoneId = utc).getOrThrow().highest
        suspend fun walked(walkId: String, startedAtMillis: Long, vararg intervals: Double) = finishSampleWalk(
            repo = repo,
            hikeId = ridge.id.value,
            walkId = walkId,
            startedAtMillis = startedAtMillis,
            coverage = TrailWalkCoverage.fromStored(intervals.toList(), 0.0),
            routeDistanceMeters = profile.totalDistanceMeters,
            routeRevision = revision
        )

        // Turned back at the fifth point of a trail that climbs to its twentieth and has no heights yet.
        walked("foot", walkStart + 86_400_000L, 0.0, profile.distances[5])
        assertThat(highest()?.title).isEqualTo("Zurich Walk")
        assertThat(highest()?.highestMeters).isEqualTo(510.0)

        val heights = RouteHeightSamples(
            routePointCount = bare.size,
            indexes = bare.indices.toList(),
            coordinates = bare,
            heights = climbingRoute().map { checkNotNull(it.elevationMeters) },
            routeRevision = revision
        )
        repo.totalsInvalidation.test {
            awaitItem()
            assertThat(repo.fillHikeElevation(ridge.id, heights).getOrThrow()).isTrue()
            awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(highest()?.hikeId).isEqualTo(ridge.id)
        assertThat(highest()?.highestMeters).isEqualTo(1_100.0)

        // A later walk, back down over the end of the climb, reached the top.
        walked("top", walkStart + 2 * 86_400_000L, profile.distances[25], profile.distances[15])
        assertThat(highest()?.highestMeters).isEqualTo(1_400.0)
    }

    @Test
    fun computeLibraryHistoryListsWhatTotalsCountsWithEachWalksOwnFigures() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig.Production, dispatcher)
        val route = climbingRoute()
        val profile = RouteProfile.from(route)
        val totalDist = profile.totalDistanceMeters
        val halfDist = profile.distances[20]
        val walkStart = ZonedDateTime.of(2026, 5, 10, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        val revision = TrailWalkRecord.routeRevision(route)
        val drawn = repo.saveDrawnTrail("Ridge", totalDist, route, walkStart - 86_400_000L).getOrThrow()
        finishSampleWalk(
            repo = repo,
            hikeId = drawn.id.value,
            walkId = "walk-half",
            startedAtMillis = walkStart,
            coverage = TrailWalkCoverage.fromStored(listOf(0.0, halfDist), halfDist),
            routeDistanceMeters = totalDist,
            routeRevision = revision
        )
        finishSampleWalk(
            repo = repo,
            hikeId = drawn.id.value,
            walkId = "walk-whole",
            startedAtMillis = walkStart + 40 * 86_400_000L,
            coverage = TrailWalkCoverage.fromStored(listOf(0.0, totalDist), totalDist),
            routeDistanceMeters = totalDist,
            routeRevision = revision
        )
        seedZurichRecording(repo, walkStart + 86_400_000L)
        val asOf = ZonedDateTime.of(2026, 7, 1, 0, 0, 0, 0, utc).toInstant().toEpochMilli()

        val history = repo.computeLibraryHistory(asOfEpochMillis = asOf, zoneId = utc).getOrThrow()
        val totals = repo.computeLibraryTotals(asOfEpochMillis = asOf, zoneId = utc).getOrThrow()

        assertThat(history.count).isEqualTo(totals.allTime.outings)
        assertThat(history.months.map { it.key }).containsExactly("month:2026-06", "month:2026-05").inOrder()
        assertThat(history.months.flatMap { month -> month.entries.map { it.key } })
            .containsExactly("walk:walk-whole", "hike:rec-zurich", "walk:walk-half")
            .inOrder()
        val half = history.months.last().entries.last()
        assertThat(half.hikeId).isEqualTo(drawn.id)
        assertThat(half.distanceMeters).isWithin(1.0).of(halfDist)
        assertThat(half.seconds).isEqualTo(3_600.0)
        assertThat(half.walk?.coveredFraction).isWithin(0.01).of(halfDist / totalDist)
    }

    @Test
    fun aRecordingWhoseLineHasNoStampsCountsByTheClockItsOwnWalkKeeps() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig.Production, dispatcher)
        val start = ZonedDateTime.of(2026, 5, 10, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        // Edit Route takes the stamps off a line it turns round; its recording's walk keeps them.
        val unstamped = climbingRoute()
        val length = RouteGeometry.routeLengthMeters(unstamped)
        val recId = HikeId("turned-round")
        repo.createOrClaimRecordingDraft(recId, start, "Turned Round").getOrThrow()
        repo.finalizeRecordingDraft(
            hikeId = recId,
            title = "Turned Round",
            customName = null,
            startedAtEpochMillis = start,
            endedAtEpochMillis = start + 5_400_000L,
            prepared = PreparedRecording(
                route = unstamped,
                distanceMeters = length,
                routeLengthMeters = length,
                recordedSeconds = 4_800.0,
                elevationGainMeters = 400.0,
                elevationLossMeters = 0.0,
                startedAtEpochMillis = start
            )
        ).getOrThrow()
        val asOf = ZonedDateTime.of(2026, 6, 1, 0, 0, 0, 0, utc).toInstant().toEpochMilli()

        val totals = repo.computeLibraryTotals(asOfEpochMillis = asOf, zoneId = utc).getOrThrow()
        val history = repo.computeLibraryHistory(asOfEpochMillis = asOf, zoneId = utc).getOrThrow()

        assertThat(totals.allTime.outings).isEqualTo(1)
        assertThat(totals.allTime.movingSeconds).isEqualTo(4_800.0)
        val entry = history.months.single().entries.single()
        assertThat(entry.key).isEqualTo("hike:${recId.value}")
        assertThat(entry.startedAtEpochMillis).isEqualTo(start)
    }

    @Suppress("LongParameterList")
    private suspend fun finishSampleWalk(
        repo: OfflineFirstHikeRepository,
        hikeId: String,
        walkId: String,
        startedAtMillis: Long,
        coverage: TrailWalkCoverage,
        routeDistanceMeters: Double,
        routeRevision: String
    ) {
        val walk = TrailWalkRecord(
            hikeId = hikeId,
            startedAtEpochMillis = startedAtMillis,
            coverage = coverage,
            bankedActiveSeconds = 3_600.0,
            phaseId = "paused",
            routeDistanceMeters = routeDistanceMeters,
            routeRevision = routeRevision,
            walkId = walkId
        )
        repo.finishWalk(walk, startedAtMillis + 3_600_000L, TrailWalkEndReason.ENDED).getOrThrow()
    }

    private suspend fun seedZurichRecording(repo: OfflineFirstHikeRepository, walkStart: Long): Double {
        val recordingRoute = (0..10).map { step ->
            RouteCoordinate(
                latitude = 47.37 + step * 0.001,
                longitude = 8.54,
                elevationMeters = 410.0 + step * 10.0,
                timestampEpochMillis = walkStart + step * 180_000L
            )
        }
        val recDist = RouteGeometry.routeLengthMeters(recordingRoute)
        val recId = HikeId("rec-zurich")
        repo.createOrClaimRecordingDraft(recId, walkStart, "Zurich Walk").getOrThrow()
        repo.finalizeRecordingDraft(
            hikeId = recId,
            title = "Zurich Walk",
            customName = null,
            startedAtEpochMillis = walkStart,
            endedAtEpochMillis = walkStart + 1_800_000L,
            prepared = PreparedRecording(
                route = recordingRoute,
                distanceMeters = recDist,
                routeLengthMeters = recDist,
                recordedSeconds = 1_800.0,
                elevationGainMeters = 100.0,
                elevationLossMeters = 0.0,
                startedAtEpochMillis = walkStart
            )
        ).getOrThrow()
        return recDist
    }

    @Test
    fun libraryLinesThinsLongRoutesExcludesRecordingDraftsAndUpdatesColor() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(
            LaunchConfig(isUiTesting = true, seedHikeCount = 2, seedNearbyTrails = true),
            dispatcher
        )
        repo.seedFixtureIfConfigured()

        val draftId = HikeId("draft-live")
        repo.createOrClaimRecordingDraft(draftId, 1_760_000_000_000L, "Live Draft").getOrThrow()

        val lines = repo.libraryLines.first()
        assertThat(lines).hasSize(5)
        assertThat(lines.map { it.hikeId }).doesNotContain(draftId)
        assertThat(lines.all { line -> line.runs.sumOf { it.size } <= LibraryLineOutline.MAXIMUM_POINTS }).isTrue()

        val firstId = lines.first().hikeId
        repo.updateRouteStyle(firstId, RouteStyleUpdate("#D85A17", RouteBorder.NONE_HEX, 3.0, RouteLinePattern.SOLID))
        val updated = repo.libraryLines.first().first { it.hikeId == firstId }
        assertThat(updated.tintHex).isEqualTo("#D85A17")
    }

    @Test
    fun aDeletedHikeTakesItsKeptLineWithItThoughNobodyWatchesTheLibrary() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val keptLines = KeptLibraryLines(File(folder.root, "lines"), LibraryStorage.Durable, dispatcher)
        val repo = createRepository(
            LaunchConfig.Production,
            dispatcher,
            libraryLineStore = LibraryLineStore(portableDb.hikeDao(), dispatcher, keptLines = keptLines)
        )
        val ridge = repo.saveDrawnTrail("Ridge", 4_000.0, climbingRoute(), 1_760_000_000_000L).getOrThrow()
        val lake = repo.saveDrawnTrail("Lake", 4_000.0, climbingRoute(), 1_760_100_000_000L).getOrThrow()
        for (hike in listOf(ridge, lake)) keptLines.keep(hike.id.value, FINGERPRINT, LINE) { true }

        assertThat(repo.deleteHike(ridge.id).isSuccess).isTrue()

        assertThat(keptLines.read(listOf(ridge, lake).associate { it.id.value to FINGERPRINT }))
            .containsExactly(lake.id.value, LINE)
    }

    /** The screen that asks for the deletion closes with it, and its scope ends. */
    @Test
    fun aDeletionWhoseCallerIsGoneOnceTheHikeIsStillTakesAllThatWasTheHikes() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val keptLines = KeptLibraryLines(File(folder.root, "lines"), LibraryStorage.Durable, dispatcher)
        lateinit var deletion: Job
        val hikeDao = object : HikeDao by portableDb.hikeDao() {
            // As Room answers: the deletion is committed, but a caller cancelled meanwhile is not told.
            override suspend fun deleteHikeById(hikeId: String): Int {
                val deleted = portableDb.hikeDao().deleteHikeById(hikeId)
                deletion.cancel()
                currentCoroutineContext().ensureActive()
                return deleted
            }
        }
        val repo = createRepository(
            LaunchConfig.Production,
            dispatcher,
            libraryLineStore = LibraryLineStore(hikeDao, dispatcher, keptLines = keptLines),
            hikeDao = hikeDao
        )
        val ridge = repo.saveDrawnTrail("Ridge", 4_000.0, climbingRoute(), 1_760_000_000_000L).getOrThrow()
        val photo = repo.addCameraPhoto(ridge.id, SeededPhotoGenerator.generateJpeg(1)).getOrThrow()
        keptLines.keep(ridge.id.value, FINGERPRINT, LINE) { true }
        assertThat(repo.hasPhotoFile(photo)).isTrue()

        deletion = launch { repo.deleteHike(ridge.id) }
        deletion.join()

        assertThat(deletion.isCancelled).isTrue()
        assertThat(portableDb.hikeDao().getHikeById(ridge.id.value)).isNull()
        assertThat(keptLines.read(mapOf(ridge.id.value to FINGERPRINT))).isEmpty()
        assertThat(localDb.hikeLocalStateDao().getByHikeId(ridge.id.value)).isNull()
        assertThat(repo.hasPhotoFile(photo)).isFalse()
    }

    @Test
    fun whatAnOutingIsReadFromIgnoresALookAndKeepsANameApartForTotals() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = createRepository(LaunchConfig.Production, dispatcher)
        val route = climbingRoute()
        val drawn = repo.saveDrawnTrail("Ridge", RouteGeometry.routeLengthMeters(route), route, 1_760_000_000_000L)
            .getOrThrow()
        val keys = portableDb.hikeDao()
        val before = keys.observeLibraryHikeKeys().first()

        // A new look and auto-follow change no outing: the History's and Totals' signals see nothing.
        repo.updateRouteStyle(drawn.id, RouteStyleUpdate("#D85A17", RouteBorder.NONE_HEX, 3.0, RouteLinePattern.SOLID))
            .getOrThrow()
        repo.setAutoFollowEnabled(drawn.id, enabled = false).getOrThrow()
        assertThat(keys.observeLibraryHikeKeys().first()).isEqualTo(before)

        // A rename is Totals' alone, whose records name their hikes; the outings are as they were.
        repo.renameHike(drawn.id, "Ridge Loop").getOrThrow()
        val renamed = keys.observeLibraryHikeKeys().first()
        assertThat(renamed).isNotEqualTo(before)
        assertThat(renamed.map { it.copy(title = "", customName = null) })
            .isEqualTo(before.map { it.copy(title = "", customName = null) })
    }

    private fun climbingRoute(): List<RouteCoordinate> = (0..40).map { step ->
        RouteCoordinate(
            latitude = 47.0 + step * 0.0009,
            longitude = 11.0,
            elevationMeters = 1_000.0 + minOf(step, 20) * 20.0
        )
    }

    private fun createRepository(
        config: LaunchConfig,
        dispatcher: CoroutineDispatcher,
        localStateDao: app.openhikes.core.database.dao.HikeLocalStateDao = localDb.hikeLocalStateDao(),
        libraryLineStore: LibraryLineStore = LibraryLineStore(portableDb.hikeDao(), dispatcher),
        hikeDao: HikeDao = portableDb.hikeDao()
    ): OfflineFirstHikeRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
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
            photoFileIo = TestPhotoFileIo(),
            commonsPhotoSource = FakeCommonsPhotoSource(),
            communityStagingManager = createTestStagingManager(dispatcher),
            gpxFileSource = object : GpxFileSource {
                override suspend fun read(uriString: String): GpxFilePayload? = null
            },
            gpxFileSink = object : GpxFileSink {
                override suspend fun write(uriString: String, xml: String): Result<Unit> = Result.success(Unit)
            },
            bundledGpxFixtureSource = object : BundledGpxFixtureSource {
                override suspend fun loadFixture(fixtureName: String): Pair<String, ByteArray>? =
                    if (fixtureName == TestFixtures.THUMSEE_LOOP_FAST_NAME ||
                        fixtureName == "${TestFixtures.THUMSEE_LOOP_FAST_NAME}.gpx"
                    ) {
                        "${TestFixtures.THUMSEE_LOOP_FAST_NAME}.gpx" to TestFixtures.thumseeLoopFastGpxBytes()
                    } else {
                        null
                    }
            },
            launchConfigHolder = LaunchConfigHolder(config),
            clock = TestClock(Instant.parse("2026-06-01T12:00:00Z")),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            libraryLineStore = libraryLineStore
        )
    }

    private class InterleavingLocalStateDao(
        private val delegate: app.openhikes.core.database.dao.HikeLocalStateDao,
        private val afterRead: suspend (String) -> Unit
    ) : app.openhikes.core.database.dao.HikeLocalStateDao by delegate {
        private val triggered = HashSet<String>()

        override suspend fun getByHikeId(hikeId: String): HikeLocalStateEntity? {
            val snapshot = delegate.getByHikeId(hikeId)
            if (triggered.add(hikeId)) {
                afterRead(hikeId)
            }
            return snapshot
        }
    }

    private companion object {
        val FINGERPRINT = ByteArray(32) { it.toByte() }
        val LINE = listOf(listOf(GeoCoordinate(47.0, 12.0), GeoCoordinate(47.1, 12.1)))
    }
}
