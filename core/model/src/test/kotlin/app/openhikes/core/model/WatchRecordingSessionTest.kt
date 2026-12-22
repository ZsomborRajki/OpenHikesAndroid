package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchRecordingSessionTest {
    private val startMillis = 1_767_225_600_000L
    private val began = WatchJournalEntry.Began(walkId = "walk-1", startedAtEpochMillis = startMillis, trailName = null)

    /** A fix [seconds] after the start, [metersNorth] north of the start, at walking pace. */
    private fun fix(seconds: Long, metersNorth: Double) = LocationFix(
        latitude = 47.0 + metersNorth / METERS_PER_DEGREE_LATITUDE,
        longitude = 19.0,
        timestampEpochMillis = startMillis + seconds * 1000L,
        horizontalAccuracyMeters = 5.0,
        elevationMeters = 500.0,
        verticalAccuracyMeters = 3.0
    )

    /** Admits and applies [fix] at its own time, as the watch does once the journal took it. */
    private fun WatchRecordingSession.record(fix: LocationFix): WatchJournalEntry.Point? {
        val point = admit(fix, fix.timestampEpochMillis) ?: return null
        val entry = WatchJournalEntry.Point(point)
        assertThat(apply(entry)).isTrue()
        return entry
    }

    @Test
    fun keptFixesAddUpByThePhonesRules() {
        val session = WatchRecordingSession.begin(began)

        session.record(fix(5, 0.0))
        session.record(fix(10, 10.0))
        session.record(fix(15, 20.0))

        assertThat(session.pointCount).isEqualTo(3)
        assertThat(session.distanceMeters).isWithin(0.5).of(20.0)
        assertThat(session.hasFixSinceResume).isTrue()
    }

    @Test
    fun aFixThePhoneWouldDropIsDroppedHereToo() {
        val session = WatchRecordingSession.begin(began)
        session.record(fix(5, 0.0))

        val inaccurate = fix(10, 10.0).copy(horizontalAccuracyMeters = 80.0)
        val tooClose = fix(11, 1.0)
        val beforeTheStart = fix(-30, 0.0)

        assertThat(session.admit(inaccurate, inaccurate.timestampEpochMillis)).isNull()
        assertThat(session.admit(tooClose, tooClose.timestampEpochMillis)).isNull()
        assertThat(WatchRecordingSession.begin(began).admit(beforeTheStart, startMillis)).isNull()
    }

    @Test
    fun admittingChangesNothingUntilTheEntryIsApplied() {
        val session = WatchRecordingSession.begin(began)

        val point = session.admit(fix(5, 0.0), startMillis + 5_000L)

        assertThat(point).isNotNull()
        assertThat(session.pointCount).isEqualTo(0)
        assertThat(session.hasFixSinceResume).isFalse()
    }

    @Test
    fun groundCoveredWhilePausedIsNeverDistance() {
        val session = WatchRecordingSession.begin(began)
        session.record(fix(5, 0.0))
        session.record(fix(10, 10.0))
        session.apply(session.pauseEntry(startMillis + 12_000L)!!)

        assertThat(session.admit(fix(20, 500.0), startMillis + 20_000L)).isNull()

        session.apply(session.resumeEntry(startMillis + 600_000L)!!)
        val resumed = session.record(fix(605, 1_000.0))!!
        session.record(fix(610, 1_010.0))

        assertThat(resumed.point.hasFlag(RecordingPointFlags.RESUMED)).isTrue()
        assertThat(session.distanceMeters).isWithin(0.5).of(20.0)
        val walk = session.finish(startMillis + 611_000L)
        assertThat(walk.points.count { it.hasFlag(RecordingPointFlags.RESUMED) }).isEqualTo(1)
    }

    @Test
    fun aFixFromBeforeTheResumeIsNotKept() {
        val session = WatchRecordingSession.begin(began)
        session.record(fix(5, 0.0))
        session.apply(session.pauseEntry(startMillis + 6_000L)!!)
        session.apply(session.resumeEntry(startMillis + 60_000L)!!)

        assertThat(session.admit(fix(30, 20.0), startMillis + 61_000L)).isNull()
        assertThat(session.hasFixSinceResume).isFalse()
    }

    @Test
    fun theClockLeavesPausesOut() {
        val session = WatchRecordingSession.begin(began)
        session.apply(WatchJournalEntry.Paused(startMillis + 60_000L))
        session.apply(WatchJournalEntry.Resumed(startMillis + 360_000L))

        assertThat(session.activeMillisAt(startMillis + 420_000L)).isEqualTo(120_000L)

        session.apply(WatchJournalEntry.Paused(startMillis + 420_000L))
        assertThat(session.isPaused).isTrue()
        assertThat(session.activeMillisAt(startMillis + 900_000L)).isEqualTo(120_000L)
    }

    @Test
    fun pausingTwiceOrResumingWhileRecordingAsksForNothing() {
        val session = WatchRecordingSession.begin(began)

        assertThat(session.resumeEntry(startMillis + 1_000L)).isNull()
        session.apply(session.pauseEntry(startMillis + 2_000L)!!)
        assertThat(session.pauseEntry(startMillis + 3_000L)).isNull()
        assertThat(session.apply(WatchJournalEntry.Paused(startMillis + 4_000L))).isFalse()
    }

    @Test
    fun aReplayedJournalRebuildsTheWalkExactly() {
        val live = WatchRecordingSession.begin(began)
        val journal = mutableListOf<WatchJournalEntry>(began)
        listOf(fix(5, 0.0), fix(10, 10.0), fix(15, 20.0)).forEach { journal += live.record(it)!! }
        live.pauseEntry(startMillis + 16_000L)!!.also { live.apply(it) }.also { journal += it }
        live.resumeEntry(startMillis + 100_000L)!!.also { live.apply(it) }.also { journal += it }
        listOf(fix(105, 400.0), fix(110, 410.0)).forEach { journal += live.record(it)!! }

        val replayed = WatchRecordingSession.replay(journal)!!

        assertThat(replayed.walkId).isEqualTo("walk-1")
        assertThat(replayed.pointCount).isEqualTo(live.pointCount)
        assertThat(replayed.distanceMeters).isEqualTo(live.distanceMeters)
        assertThat(replayed.lastRecordedAtEpochMillis).isEqualTo(live.lastRecordedAtEpochMillis)
        assertThat(replayed.finish(startMillis + 111_000L)).isEqualTo(live.finish(startMillis + 111_000L))
    }

    @Test
    fun aJournalWithoutItsStartIsNoWalk() {
        assertThat(WatchRecordingSession.replay(emptyList())).isNull()
        assertThat(WatchRecordingSession.replay(listOf(WatchJournalEntry.Paused(startMillis)))).isNull()
    }

    @Test
    fun replaySkipsEntriesThatDoNotFollow() {
        val point = RecordingPoint(47.0, 19.0, startMillis + 5_000L, 5.0)
        val entries = listOf(
            began,
            WatchJournalEntry.Point(point),
            WatchJournalEntry.Point(point),
            WatchJournalEntry.Resumed(startMillis + 6_000L),
            WatchJournalEntry.Began("walk-2", startMillis, null)
        )

        val replayed = WatchRecordingSession.replay(entries)!!

        assertThat(replayed.walkId).isEqualTo("walk-1")
        assertThat(replayed.pointCount).isEqualTo(1)
        assertThat(replayed.isPaused).isFalse()
    }

    @Test
    fun continuingAfterTheProcessDiedMakesTheGapAPause() {
        val session = WatchRecordingSession.begin(began)
        session.record(fix(5, 0.0))
        session.record(fix(10, 10.0))

        val entries = session.continueEntries(startMillis + 3_600_000L)
        entries.forEach { assertThat(session.apply(it)).isTrue() }
        session.record(fix(3_605, 2_000.0))
        session.record(fix(3_610, 2_010.0))

        assertThat(entries).containsExactly(
            WatchJournalEntry.Paused(startMillis + 10_000L),
            WatchJournalEntry.Resumed(startMillis + 3_600_000L)
        ).inOrder()
        assertThat(session.distanceMeters).isWithin(0.5).of(20.0)
        assertThat(session.activeMillisAt(startMillis + 3_610_000L)).isEqualTo(20_000L)
    }

    @Test
    fun aWalkThatWasPausedStaysPausedWhenContinued() {
        val session = WatchRecordingSession.begin(began)
        session.apply(WatchJournalEntry.Paused(startMillis + 5_000L))

        assertThat(session.continueEntries(startMillis + 60_000L)).isEmpty()
        assertThat(session.isPaused).isTrue()
    }

    /** A walk of two fixes that then stood still: three more, scattered, before it paused itself. */
    private fun pausedByItself(): WatchRecordingSession = WatchRecordingSession.begin(began).apply {
        record(fix(5, 0.0))
        record(fix(10, 10.0))
        listOf(fix(20, 16.0), fix(30, 9.0), fix(40, 17.0)).forEach { record(it) }
        assertThat(pointCount).isEqualTo(5)
        assertThat(apply(checkNotNull(autoPauseEntry(startMillis + 10_000L)))).isTrue()
    }

    @Test
    fun aWalkThatPausesItselfBreaksWhereTheHikerStoppedAndTakesBackTheScatterSince() {
        val session = pausedByItself()

        assertThat(session.isPaused).isTrue()
        assertThat(session.isAutoPaused).isTrue()
        assertThat(session.pointCount).isEqualTo(2)
        assertThat(session.distanceMeters).isWithin(0.5).of(10.0)
        assertThat(session.activeMillisAt(startMillis + 400_000L)).isEqualTo(10_000L)

        session.apply(session.resumeEntry(startMillis + 500_000L)!!)
        assertThat(session.isAutoPaused).isFalse()
        val resumed = session.record(fix(505, 30.0))!!
        assertThat(resumed.point.hasFlag(RecordingPointFlags.RESUMED)).isTrue()
        assertThat(session.distanceMeters).isWithin(0.5).of(10.0)
    }

    @Test
    fun walkingOnBringsTheResumeAndTheGroundSinceByTheRulesOfAnyOtherFix() {
        val session = pausedByItself()
        val stoppedAt = checkNotNull(session.pausedAtEpochMillis)
        val resumedAt = stoppedAt + 400_000L
        val second = (resumedAt - startMillis) / 1_000L
        val fixes = listOf(fix(second, 100.0), fix(second + 5, 100.5), fix(second + 10, 115.0))
        val departure = WatchAutoPause.Departure(
            sinceEpochMillis = resumedAt,
            walkedAway = fixes.map { WatchAutoPause.HeldFix(it, it.timestampEpochMillis) }
        )
        val distanceBefore = session.distanceMeters

        val entries = session.walkOnEntries(departure)

        assertThat(session.isAutoPaused).isTrue()
        assertThat(entries.first()).isEqualTo(WatchJournalEntry.Resumed(resumedAt))
        // The second fix is too near the first to be a step, as while recording.
        assertThat(entries.drop(1).map { (it as WatchJournalEntry.Point).point.timestampEpochMillis })
            .containsExactly(resumedAt, resumedAt + 10_000L).inOrder()
        entries.forEach { assertThat(session.apply(it)).isTrue() }
        assertThat(session.isPaused).isFalse()
        assertThat(session.distanceMeters - distanceBefore).isWithin(0.1).of(15.0)
        assertThat(session.walkOnEntries(departure)).isEmpty()
    }

    @Test
    fun aPauseByHandTakesOverTheWalksOwnAndStillCountsFromTheStop() {
        val session = pausedByItself()

        assertThat(session.apply(session.pauseEntry(startMillis + 60_000L)!!)).isTrue()

        assertThat(session.isPaused).isTrue()
        assertThat(session.isAutoPaused).isFalse()
        assertThat(session.pauseEntry(startMillis + 61_000L)).isNull()
        assertThat(session.activeMillisAt(startMillis + 400_000L)).isEqualTo(10_000L)
        assertThat(session.lastRecordedAtEpochMillis).isEqualTo(startMillis + 10_000L)
    }

    @Test
    fun onlyAWalkThatPausedItselfResumesWhenContinued() {
        val byItself = pausedByItself()
        val takenOver = pausedByItself().apply { apply(pauseEntry(startMillis + 60_000L)!!) }

        assertThat(byItself.continueEntries(startMillis + 900_000L))
            .containsExactly(WatchJournalEntry.Resumed(startMillis + 900_000L))
        assertThat(takenOver.continueEntries(startMillis + 900_000L)).isEmpty()
    }

    @Test
    fun aWalkPausesItselfOnlyWhileRecordingAndNotFromBeforeItResumed() {
        val session = WatchRecordingSession.begin(began)
        assertThat(session.autoPauseEntry(startMillis - 1L)).isNull()
        session.record(fix(5, 0.0))
        session.apply(session.pauseEntry(startMillis + 6_000L)!!)
        assertThat(session.autoPauseEntry(startMillis + 7_000L)).isNull()
        assertThat(session.apply(WatchJournalEntry.AutoPaused(startMillis + 7_000L))).isFalse()
        assertThat(session.isAutoPaused).isFalse()

        session.apply(session.resumeEntry(startMillis + 60_000L)!!)
        assertThat(session.autoPauseEntry(startMillis + 30_000L)).isNull()
        assertThat(session.autoPauseEntry(startMillis + 60_000L)).isNotNull()
    }

    @Test
    fun aReplayedJournalKnowsThatTheWalkHadPausedItself() {
        val live = WatchRecordingSession.begin(began)
        val journal = mutableListOf<WatchJournalEntry>(began)
        listOf(fix(5, 0.0), fix(10, 10.0), fix(20, 16.0), fix(30, 9.0)).forEach { journal += live.record(it)!! }
        live.autoPauseEntry(startMillis + 10_000L)!!.also { live.apply(it) }.also { journal += it }

        val replayed = WatchRecordingSession.replay(journal)!!

        assertThat(replayed.isAutoPaused).isTrue()
        assertThat(replayed.distanceMeters).isEqualTo(live.distanceMeters)
        assertThat(replayed.finish(replayed.lastRecordedAtEpochMillis))
            .isEqualTo(live.finish(live.lastRecordedAtEpochMillis))
        assertThat(replayed.finish(replayed.lastRecordedAtEpochMillis).endedAtEpochMillis)
            .isEqualTo(startMillis + 10_000L)
    }

    @Test
    fun aWalkEndsNoEarlierThanItsJournal() {
        val session = WatchRecordingSession.begin(began)
        session.record(fix(5, 0.0))
        session.record(fix(10, 10.0))

        val walk = session.finish(startMillis)

        assertThat(walk.endedAtEpochMillis).isEqualTo(startMillis + 10_000L)
        assertThat(walk.startedAtEpochMillis).isEqualTo(startMillis)
        assertThat(walk.points).hasSize(2)
    }

    private companion object {
        const val METERS_PER_DEGREE_LATITUDE = 111_195.0
    }

    @Test
    fun aPointAfterALostRecordIsAlwaysABreakInTheLine() {
        val first = checkNotNull(WatchRecordingSession.begin(began).admit(fix(5, 0.0), startMillis + 5_000L))
        val walkedOn = checkNotNull(WatchRecordingSession.begin(began).admit(fix(15, 20.0), startMillis + 15_000L))
        val tooFar = walkedOn.copy(latitude = 47.0 + 500.0 / METERS_PER_DEGREE_LATITUDE)
        val lost = WatchJournalEntry.Unreadable

        for (next in listOf(walkedOn, tooFar)) {
            val replayed = checkNotNull(
                WatchRecordingSession.replay(
                    listOf(began, WatchJournalEntry.Point(first), lost, WatchJournalEntry.Point(next))
                )
            )

            assertThat(replayed.pointCount).isEqualTo(2)
            assertThat(replayed.distanceMeters).isEqualTo(0.0)
            assertThat(
                replayed.finish(startMillis + 20_000L).points.last().hasFlag(RecordingPointFlags.RESUMED)
            ).isTrue()
        }
    }

    @Test
    fun aShortPauseWhoseRecordsWereAllLostIsNeverDistance() {
        // A ten-second pause the hiker walked through: its pause, its resume, and the first point
        // after it (the one carrying the break) all lost. What is left reads as two points twenty
        // seconds apart at a walking pace, and still must not be joined.
        val session = WatchRecordingSession.begin(began)
        val before = checkNotNull(session.admit(fix(5, 0.0), startMillis + 5_000L))
        session.apply(WatchJournalEntry.Point(before))
        val paused = checkNotNull(session.pauseEntry(startMillis + 6_000L)).also(session::apply)
        val resumed = checkNotNull(session.resumeEntry(startMillis + 16_000L)).also(session::apply)
        val firstAfter = checkNotNull(session.admit(fix(20, 15.0), startMillis + 20_000L))
        session.apply(WatchJournalEntry.Point(firstAfter))
        val later = checkNotNull(session.admit(fix(25, 20.0), startMillis + 25_000L))
        val journal =
            listOf(began, WatchJournalEntry.Point(before), paused, resumed, WatchJournalEntry.Point(firstAfter))
        val lostAll =
            journal.mapIndexed { index, entry -> if (index in 2..4) WatchJournalEntry.Unreadable else entry } +
                WatchJournalEntry.Point(later)

        val replayed = checkNotNull(WatchRecordingSession.replay(lostAll))

        assertThat(replayed.pointCount).isEqualTo(2)
        assertThat(replayed.distanceMeters).isEqualTo(0.0)
        assertThat(replayed.finish(startMillis + 30_000L).points.last().hasFlag(RecordingPointFlags.RESUMED)).isTrue()
    }

    @Test
    fun aCourseOfAFullTurnIsKeptAsDueNorthAndEveryKeptPointIsValid() {
        val session = WatchRecordingSession.begin(began)
        val north = fix(5, 0.0).copy(courseDegrees = 360.0, speedMps = 1.2)

        val point = checkNotNull(session.admit(north, north.timestampEpochMillis))

        assertThat(point.courseDegrees).isEqualTo(0.0)
        assertThat(WatchWalk.isValidPoint(point)).isTrue()
    }
}
