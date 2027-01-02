package app.openhikes.core.data

import app.cash.turbine.test
import app.openhikes.core.model.EditedLine
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.LibraryHistory
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingPreparationResult
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteEditOutcome
import app.openhikes.core.model.RouteEditRefusal
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.RouteTrim
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What the app's hike library answers and what the fake that stands in for it in every other test
 * must answer too. Each case runs once against each: `OfflineFirstHikeRepositoryContractTest` on
 * databases in memory, and `FakeHikeRepositoryContractTest`.
 *
 * A case belongs here when a screen's test could pass on a library the app never has. It reads the
 * library only through [HikeRepository], as the screens do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class HikeRepositoryContract {
    /** An empty library doing its work on [dispatcher], by a [TestClock] that was not moved. */
    protected abstract fun emptyLibrary(dispatcher: CoroutineDispatcher): HikeRepository

    private val hikeId = HikeId("2b1f0c4e-9a7d-4c3b-8e21-5f6a7b8c9d0e")
    private val endedAt = STARTED_AT + 200_000L
    private val prepared: PreparedRecording by lazy {
        val points = List(20) { index ->
            RecordingPoint(
                latitude = 47.0 + index * METERS_BETWEEN_POINTS / METERS_PER_DEGREE,
                longitude = 13.0,
                timestampEpochMillis = STARTED_AT + index * 10_000L,
                horizontalAccuracyMeters = 5.0,
                elevationMeters = 500.0 + index * 4.0
            )
        }
        (RecordingPreparation.prepare(points, STARTED_AT) as RecordingPreparationResult.Success).prepared
    }

    @Test
    fun finishingARecordingKeepsTheHikeWithTheWalkItWas() = onLibrary { library ->
        val saved = library.finishRecording()

        assertThat(saved.id).isEqualTo(hikeId)
        assertThat(library.hike().isRecording).isFalse()
        assertIsTheRecordedWalk(library.walks().single())
        assertThat(library.summary().walkCount).isEqualTo(1)
    }

    @Test
    fun aDrawnTrailIsKeptUnderTheIdItWasGiven() = onLibrary { library ->
        assertThat(library.drawnTrail(id = hikeId).id).isEqualTo(hikeId)

        assertThat(library.hike().title).isEqualTo("Ridge")
    }

    @Test
    fun aDrawnTrailNeverReplacesAHikeWithItsId() = onLibrary { library ->
        library.finishRecording()
        val before = library.hike()
        val line = prepared.route.map { it.copy(timestampEpochMillis = null) }

        val refused = library.saveDrawnTrail("Ridge", 100.0, line, STARTED_AT, hikeId = hikeId)

        assertThat(refused.isFailure).isTrue()
        assertThat(library.hike()).isEqualTo(before)
        assertIsTheRecordedWalk(library.walks().single())
    }

    @Test
    fun walkSnapshotIncludesItsOwnTrailAndDisappearsWithIt() = onLibrary { library ->
        library.finishRecording()
        val walk = library.walks().single()
        library.addPlace(hikeId, place("Bench")).getOrThrow()
        library.addPickedPhoto(hikeId, twoByTwoBmp(), photoId = PHOTO_ID).getOrThrow()
        val snapshots = library.observeWalkWithHike(hikeId, walk.id)
        assertThat(snapshots.first()).isEqualTo(WalkWithHike(library.hike(), walk))
        assertThat(library.observeWalkWithHike(HikeId("other"), walk.id).first()).isNull()
        assertThat(library.observeWalkWithHike(hikeId, "missing").first()).isNull()

        library.deleteHike(hikeId).getOrThrow()
        assertThat(snapshots.first()).isNull()
    }

    @Test
    fun aHikesNameIsToldAgainOnlyOnceItIsRenamed() = onLibrary { library ->
        library.finishRecording()
        library.observeDisplayTitle(hikeId).test {
            assertThat(awaitItem()).isEqualTo(library.hike().displayTitle)

            library.setAutoFollowEnabled(hikeId, enabled = false).getOrThrow()
            library.renameHike(hikeId, "Lake Loop").getOrThrow()
            assertThat(awaitItem()).isEqualTo("Lake Loop")

            library.deleteHike(hikeId).getOrThrow()
            assertThat(awaitItem()).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun finishingARecordingAgainChangesNothing() = onLibrary { library ->
        library.finishRecording()
        val hike = library.hike()
        val walk = library.walks().single()

        val again = library.finalizeRecordingDraft(hikeId, "Another Name", "Mine", STARTED_AT, endedAt + 1L, prepared)

        assertThat(again.getOrThrow().hike.id).isEqualTo(hikeId)
        assertThat(library.hike()).isEqualTo(hike)
        assertThat(library.walks()).containsExactly(walk)
        assertThat(library.hikes.first()).hasSize(1)
    }

    @Test
    fun aRecordingThatEndedBeforeItBeganEndsAsItBegins() = onLibrary { library ->
        library.createOrClaimRecordingDraft(hikeId, STARTED_AT, "Morning Hike").getOrThrow()
        library.finalizeRecordingDraft(hikeId, "Morning Hike", null, STARTED_AT, STARTED_AT - 1L, prepared).getOrThrow()

        assertThat(library.walks().single().endedAtEpochMillis).isEqualTo(STARTED_AT)
    }

    @Test
    fun aFinishedRecordingKeepsWhatItsDraftWasGiven() = onLibrary { library ->
        library.createOrClaimRecordingDraft(hikeId, STARTED_AT, "Morning Hike").getOrThrow()
        library.setAutoFollowEnabled(hikeId, enabled = false).getOrThrow()
        library.addPlace(hikeId, place("Bench")).getOrThrow()

        library.finalizeRecordingDraft(hikeId, "Morning Hike", null, STARTED_AT, endedAt, prepared).getOrThrow()

        assertThat(library.hike().autoFollowEnabled).isFalse()
        assertThat(library.hike().places.map { it.name }).containsExactly("Bench")
    }

    @Test
    fun aFinishedRecordingKnowsItsClimbAndTheLineItWasMeasuredOn() = onLibrary { library ->
        library.finishRecording()

        val local = requireNotNull(library.observeLocalState(hikeId).first())
        assertThat(local.ownsRecordingDraft).isFalse()
        assertThat(local.climbMeters).isEqualTo(prepared.elevationGainMeters)
        assertThat(local.elevationRouteRevision).isEqualTo(RouteElevationRevision.of(prepared.route))
        assertThat(library.summary().climbMeters).isEqualTo(prepared.elevationGainMeters)
    }

    @Test
    fun aFinishedRecordingIsOneOuting() = onLibrary { library ->
        library.finishRecording()

        val outing = library.history().months.single().entries.single()
        assertThat(outing.hikeId).isEqualTo(hikeId)
        assertThat(outing.walk).isNull()
    }

    @Test
    fun cuttingARecordedHikeCutsItsWalkAndRevertingPutsBothBack() = onLibrary { library ->
        library.finishRecording()
        val walk = library.walks().single()
        val climb = library.summary().climbMeters
        val line = library.hike().route
        val edited = requireNotNull(firstHalfOf(line))

        assertThat(library.applyRouteEdit(hikeId, line, edited)).isEqualTo(RouteEditOutcome.Saved(edited.route))

        val cut = library.walks().single()
        assertThat(cut.id).isEqualTo(walk.id)
        assertThat(cut.routeRevision).isEqualTo(edited.revision)
        assertThat(cut.routeDistanceMeters).isEqualTo(edited.lengthMeters)
        assertThat(library.summary().climbMeters).isLessThan(requireNotNull(climb))
        assertThat(library.observeLocalState(hikeId).first()?.elevationRouteRevision)
            .isEqualTo(RouteElevationRevision.of(edited.route))

        library.revertRouteEdit(hikeId, library.hike().route)

        assertThat(library.hike().route).isEqualTo(line)
        assertThat(library.walks()).containsExactly(walk)
        assertThat(library.summary().climbMeters).isEqualTo(climb)
    }

    @Test
    fun aLineOfOnePointIsNoRouteToSave() = onLibrary { library ->
        library.finishRecording()
        val line = library.hike().route
        val point = requireNotNull(firstHalfOf(line)).copy(route = line.take(1))

        assertThat(library.applyRouteEdit(hikeId, line, point))
            .isEqualTo(RouteEditOutcome.Refused(RouteEditRefusal.NOT_SAVED))
        assertThat(library.hike().route).isEqualTo(line)
    }

    @Test
    fun aWatchWalkIsAHikeWithTheWalkItWas() = onLibrary { library ->
        val saved = library.saveWatchWalk(hikeId, "Watch Hike", STARTED_AT, endedAt, prepared).getOrThrow()

        assertThat(saved?.id).isEqualTo(hikeId)
        assertThat(library.hike().title).isEqualTo("Watch Hike")
        assertThat(library.hike().customName).isNull()
        assertIsTheRecordedWalk(library.walks().single())
        assertThat(library.history().count).isEqualTo(1)
    }

    @Test
    fun aWatchWalkSentAgainChangesNothing() = onLibrary { library ->
        library.saveWatchWalk(hikeId, "Watch Hike", STARTED_AT, endedAt, prepared).getOrThrow()
        val hike = library.hike()
        val walk = library.walks().single()

        val again = library.saveWatchWalk(hikeId, "Another Name", STARTED_AT, endedAt, prepared)

        assertThat(again.getOrThrow()).isNull()
        assertThat(library.hike()).isEqualTo(hike)
        assertThat(library.walks()).containsExactly(walk)
    }

    @Test
    fun finishingAWalkTwiceKeepsItOnceUnderItsOwnId() = onLibrary { library ->
        val trail = library.drawnTrail()
        val record = walkAlong(trail, walkId = "walk-one")
        library.saveWalkInProgress(trail.id, record).getOrThrow()

        val first = library.finishWalk(record, endedAt, TrailWalkEndReason.ENDED).getOrThrow()
        val second = library.finishWalk(record, endedAt, TrailWalkEndReason.ENDED).getOrThrow()

        assertThat(first?.id).isEqualTo("walk-one")
        assertThat(second).isEqualTo(first)
        assertThat(library.walks(trail.id)).containsExactly(first)
        assertThat(library.observeWalk("walk-one").first()).isEqualTo(first)
        assertThat(library.getOpenWalksInProgress().getOrThrow()).isEmpty()
        assertThat(library.history().count).isEqualTo(1)
    }

    @Test
    fun aWalkWithoutAnIdOfItsOwnIsNamedByItsTrailAndStart() = onLibrary { library ->
        val trail = library.drawnTrail()
        val record = walkAlong(trail, walkId = null)

        val kept = library.finishWalk(record, endedAt, TrailWalkEndReason.ENDED).getOrThrow()

        assertThat(kept?.id).isEqualTo(record.durableWalkId)
    }

    @Test
    fun finishingAWalkLeavesAnotherWalkUnderWayOnItsTrailAlone() = onLibrary { library ->
        val trail = library.drawnTrail()
        val underWay = walkAlong(trail, walkId = "walk-two")
        library.saveWalkInProgress(trail.id, underWay).getOrThrow()

        library.finishWalk(walkAlong(trail, walkId = "walk-one"), endedAt, TrailWalkEndReason.ENDED).getOrThrow()

        assertThat(library.getOpenWalksInProgress().getOrThrow()).containsExactly(underWay)
    }

    @Test
    fun aWalkTooShortToKeepOrAlongNoHikeLeavesNothing() = onLibrary { library ->
        val trail = library.drawnTrail()
        val short = walkAlong(trail, walkId = "short").copy(coverage = coverageUpTo(50.0))
        library.saveWalkInProgress(trail.id, short).getOrThrow()
        val gone = walkAlong(trail, walkId = "gone").copy(hikeId = "no-such-hike")

        assertThat(library.finishWalk(short, endedAt, TrailWalkEndReason.ENDED).getOrThrow()).isNull()
        assertThat(library.finishWalk(gone, endedAt, TrailWalkEndReason.ENDED).getOrThrow()).isNull()

        assertThat(library.walks(trail.id)).isEmpty()
        assertThat(library.walks(HikeId("no-such-hike"))).isEmpty()
        assertThat(library.getOpenWalksInProgress().getOrThrow()).isEmpty()
    }

    @Test
    fun aDeletedHikeTakesItsWalksAndItsEditsWithIt() = onLibrary { library ->
        library.finishRecording()
        val line = library.hike().route
        library.applyRouteEdit(hikeId, line, requireNotNull(firstHalfOf(line)))

        library.deleteHike(hikeId).getOrThrow()

        assertThat(library.observeHike(hikeId).first()).isNull()
        assertThat(library.walks()).isEmpty()
        assertThat(library.loadRouteEditSources(hikeId)).isNull()
        // The same id again, as a restored backup or a watch's walk sent again brings it, starts afresh.
        library.saveWatchWalk(hikeId, "Watch Hike", STARTED_AT, endedAt, prepared).getOrThrow()
        assertThat(library.loadRouteEditSources(hikeId)?.edit?.original).isNull()
        assertThat(library.walks()).hasSize(1)
    }

    @Test
    fun aHikeThatIsNotThereCannotBeDeleted() = onLibrary { library ->
        assertThat(library.deleteHike(hikeId).exceptionOrNull()).isInstanceOf(NoSuchElementException::class.java)
    }

    @Test
    fun onlyDraftsThisDeviceOwnsAreSweptNeverAFinishedHike() = onLibrary { library ->
        val kept = HikeId("kept-draft")
        library.finishRecording()
        library.createOrClaimRecordingDraft(HikeId("left-draft"), STARTED_AT, "Left").getOrThrow()
        library.createOrClaimRecordingDraft(kept, STARTED_AT, "Kept").getOrThrow()

        assertThat(library.deleteOwnedOrphanedRecordingDrafts(exceptHikeId = kept).getOrThrow()).isEqualTo(1)
        library.deleteRecordingDraft(hikeId).getOrThrow()

        assertThat(library.observeHike(HikeId("left-draft")).first()).isNull()
        assertThat(library.observeHike(kept).first()?.isRecording).isTrue()
        assertThat(library.hike().isRecording).isFalse()
    }

    @Test
    fun hikesOfTheSameMomentAreListedById() = onLibrary { library ->
        for (id in listOf("c", "a", "b")) {
            library.saveWatchWalk(HikeId(id), "Watch Hike", STARTED_AT, endedAt, prepared).getOrThrow()
        }

        assertThat(library.hikes.first().map { it.id.value }).containsExactly("a", "b", "c").inOrder()
        assertThat(library.libraryLines.first().map { it.hikeId.value }).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun aPlaceFromTheMapIsKeptOnceAndStamped() = onLibrary { library ->
        val hut = place("Hut").copy(id = "found-1", osm = TrailPlaceOsm("node", 42L))
        val trail = library.drawnTrail(places = listOf(hut))

        assertThat(library.addPlace(trail.id, hut.copy(id = "found-2")).getOrThrow()).isFalse()
        assertThat(library.addPlace(trail.id, place("Bench")).getOrThrow()).isTrue()

        val (kept, bench) = requireNotNull(library.observeHike(trail.id).first()).places
        assertThat(kept.id).isEqualTo("${trail.id.value}:osm-node-42")
        assertThat(kept.createdAtEpochMillis).isEqualTo(STARTED_AT)
        assertThat(bench.name).isEqualTo("Bench")
        assertThat(bench.createdAtEpochMillis).isGreaterThan(0L)
    }

    @Test
    fun aPhotoPickedAgainUnderItsIdIsThePhotoItWas() = onLibrary { library ->
        val trail = library.drawnTrail()
        val picture = twoByTwoBmp()

        val first = library.addPickedPhoto(trail.id, picture, photoId = PHOTO_ID).getOrThrow()
        val again = library.addPickedPhoto(trail.id, picture, photoId = PHOTO_ID).getOrThrow()

        assertThat(again).isEqualTo(first)
        assertThat(library.observeHike(trail.id).first()?.photos).containsExactly(first)
    }

    @Test
    fun aCommunityTrailIsSavedOnceAndDoesNotFollowByItself() = onLibrary { library ->
        val curated = CommunityTestFixtures.almbachklammTrail()
        val listing = curated.toListing()

        val saved = library.importCommunityTrail(listing, curated.route).getOrThrow()
        val again = library.importCommunityTrail(listing, curated.route).getOrThrow()

        assertThat(again.hikeId).isEqualTo(saved.hikeId)
        val hike = requireNotNull(library.observeHike(saved.hikeId).first())
        assertThat(hike.autoFollowEnabled).isFalse()
        assertThat(hike.commonsPhotosAsked).isFalse()
        assertThat(library.hikes.first()).hasSize(1)
    }

    @Test
    fun whatBringsNoDateOfItsOwnIsDatedByTheClock() = onLibrary { library ->
        val now = TestClock.DEFAULT_START_INSTANT.toEpochMilli()
        val trail = library.drawnTrail()
        val curated = CommunityTestFixtures.almbachklammTrail()

        val taken = library.addCameraPhoto(trail.id, twoByTwoBmp()).getOrThrow()
        val picked = library.addPickedPhoto(trail.id, twoByTwoBmp()).getOrThrow()
        val saved = library.importCommunityTrail(curated.toListing(), curated.route).getOrThrow()

        assertThat(taken.capturedAtEpochMillis).isEqualTo(now)
        assertThat(picked.capturedAtEpochMillis).isEqualTo(now)
        assertThat(library.observeHike(saved.hikeId).first()?.dateEpochMillis).isEqualTo(now)
    }

    private fun onLibrary(case: suspend (HikeRepository) -> Unit): TestResult = runTest {
        case(emptyLibrary(UnconfinedTestDispatcher(testScheduler)))
    }

    protected suspend fun HikeRepository.finishRecording(): Hike {
        createOrClaimRecordingDraft(hikeId, STARTED_AT, "Morning Hike").getOrThrow()
        return finalizeRecordingDraft(hikeId, "Morning Hike", null, STARTED_AT, endedAt, prepared).getOrThrow().hike
    }

    private suspend fun HikeRepository.hike(): Hike = requireNotNull(observeHike(hikeId).first())

    private suspend fun HikeRepository.summary(): HikeSummary = hikes.first().single { it.id == hikeId }

    private suspend fun HikeRepository.walks(of: HikeId = hikeId): List<HikeWalk> = observeWalks(of).first()

    private suspend fun HikeRepository.history(): LibraryHistory =
        computeLibraryHistory(asOfEpochMillis = endedAt + A_DAY_MILLIS, zoneId = ZoneOffset.UTC).getOrThrow()

    private suspend fun HikeRepository.drawnTrail(
        places: List<TrailPoint> = emptyList(),
        id: HikeId = HikeId("7c1e5a90-3b62-4f0d-9a58-d2c4e6f8a1b3")
    ): Hike {
        // Without times: a line with a clock would be an outing of its own.
        val line = prepared.route.map { it.copy(timestampEpochMillis = null) }
        return saveDrawnTrail(
            title = "Ridge",
            distanceMeters = RouteGeometry.routeLengthMeters(line),
            route = line,
            madeOnEpochMillis = STARTED_AT,
            places = places,
            hikeId = id
        ).getOrThrow()
    }

    private fun assertIsTheRecordedWalk(walk: HikeWalk) {
        assertThat(walk.hikeId).isEqualTo(hikeId)
        assertThat(walk.endReason).isEqualTo(TrailWalkEndReason.RECORDED)
        assertThat(walk.startedAtEpochMillis).isEqualTo(STARTED_AT)
        assertThat(walk.endedAtEpochMillis).isEqualTo(endedAt)
        assertThat(walk.distanceMeters).isEqualTo(prepared.distanceMeters)
        assertThat(walk.durationSeconds).isEqualTo(prepared.recordedSeconds)
        assertThat(walk.coveredIntervals).containsExactly(0.0, prepared.routeLengthMeters).inOrder()
        assertThat(walk.furthestDistanceMeters).isEqualTo(prepared.routeLengthMeters)
        assertThat(walk.routeDistanceMeters).isEqualTo(prepared.routeLengthMeters)
        assertThat(walk.routeRevision).isEqualTo(TrailWalkRecord.routeRevision(prepared.route))
    }

    private fun walkAlong(trail: Hike, walkId: String?) = TrailWalkRecord(
        hikeId = trail.id.value,
        startedAtEpochMillis = STARTED_AT,
        coverage = coverageUpTo(300.0),
        routeDistanceMeters = trail.distanceMeters,
        routeRevision = TrailWalkRecord.routeRevision(trail.route),
        walkId = walkId
    )

    private fun coverageUpTo(meters: Double): TrailWalkCoverage =
        TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(meters)

    private fun firstHalfOf(line: List<RouteCoordinate>): EditedLine? {
        val distances = RouteTrim.distances(line)
        return EditedLine.build(
            whole = line,
            distances = distances,
            cuts = EditedLine.Cuts(range = 0.0..distances[line.size / 2]),
            replacing = line
        )
    }

    private fun place(name: String) = TrailPoint(
        id = "",
        hikeId = hikeId,
        coordinate = GeoCoordinate(47.0005, 13.0),
        name = name
    )

    private companion object {
        const val STARTED_AT = 1_767_225_600_000L
        const val A_DAY_MILLIS = 86_400_000L
        const val METERS_BETWEEN_POINTS = 20.0
        const val METERS_PER_DEGREE = 111_195.0
        const val PHOTO_ID = "6f1f4a52-3a4b-4a0c-9d55-0d3a4f0c2b11"
    }
}
