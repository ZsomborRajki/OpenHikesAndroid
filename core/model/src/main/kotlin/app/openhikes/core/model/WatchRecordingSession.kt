package app.openhikes.core.model

import kotlin.math.abs

/**
 * One line of the watch's recording journal: the walk began, a fix was kept, or the hiker paused
 * or resumed. The journal is these entries in the order they happened, written as each happens, so
 * replaying them rebuilds the walk exactly as it stood ([WatchRecordingSession.replay]).
 */
sealed interface WatchJournalEntry {
    /**
     * Always the first entry, and only the first. [clockMark] is the hike clock as the walk began,
     * for a later process to carry on; `null` in a journal written before it was kept.
     */
    data class Began(
        val walkId: String,
        val startedAtEpochMillis: Long,
        val trailName: String?,
        val clockMark: HikeClockMark? = null
    ) : WatchJournalEntry

    /**
     * A fix the recording rules kept, as it was kept: it is never gated again on replay.
     * [clockMark] only on the first after the watch's own clock was changed
     * ([WatchRecordingSession.newsOfClock]).
     */
    data class Point(val point: RecordingPoint, val clockMark: HikeClockMark? = null) : WatchJournalEntry

    data class Paused(val atEpochMillis: Long) : WatchJournalEntry

    /** [clockMark] as in [Began]: a walk carried on after a reboot has a clock measured in the new one. */
    data class Resumed(val atEpochMillis: Long, val clockMark: HikeClockMark? = null) : WatchJournalEntry

    /**
     * A record the journal holds but can no longer read (a damaged line, or one a later version
     * wrote). Never written; reading puts it where the record was, so a replay knows something
     * happened there ([WatchRecordingSession.apply]) and keeps every record after it.
     */
    data object Unreadable : WatchJournalEntry
}

/**
 * A walk being recorded on the watch, by the phone's own recording rules rather than a copy of
 * them: a fix opens past [RecordingFixWindow], passes [RecordingFixPolicy] against the last kept
 * point, takes its height from [AltitudePolicy] and its course from [LocationFixPolicy], and is
 * summed by [RecordingDistanceAccumulator]. A pause closes the window; the first point after it
 * carries [RecordingPointFlags.RESUMED] and is gated against nothing, so the ground covered while
 * paused is a break in the line and never distance, as on the phone.
 *
 * Nothing here touches a file or a clock. The watch asks [admit] whether a fix becomes a point,
 * writes the point to its journal, and only then [apply]s it, so what the session holds is never
 * ahead of what is on disk. The same [apply] rebuilds a session from its journal after the
 * process died ([replay]); a replayed point is not gated again, because the rules depend on the
 * time it was kept.
 */
class WatchRecordingSession private constructor(began: WatchJournalEntry.Began) {
    val walkId: String = began.walkId
    val startedAtEpochMillis: Long = began.startedAtEpochMillis
    val trailName: String? = began.trailName

    private val recorded = ArrayList<RecordingPoint>()
    private val pauses = ArrayList<RecordingPauseInterval>()
    private val accumulator = RecordingDistanceAccumulator()
    private val window = RecordingFixWindow(startedAtEpochMillis)
    private var lastKept: RecordingPoint? = null
    private var resumesAfterPause = false

    /** A record before the next point could not be read: the point may not follow the last one. */
    private var gapPending = false

    /** The hike clock as the journal last marked it, for a walk carried on by a later process. */
    var clockMark: HikeClockMark? = began.clockMark
        private set

    /** When the journal last recorded anything: a point, a pause or a resume, or the start. */
    var lastRecordedAtEpochMillis: Long = startedAtEpochMillis
        private set

    val isPaused: Boolean
        get() = pauses.lastOrNull()?.endedAtEpochMillis == null && pauses.isNotEmpty()

    val distanceMeters: Double
        get() = accumulator.distanceMeters

    val pointCount: Int
        get() = recorded.size

    /** Whether a point has been kept since the walk began or last resumed. */
    val hasFixSinceResume: Boolean
        get() = lastKept != null

    /** When the open pause began, or `null` while recording. */
    val pausedAtEpochMillis: Long?
        get() = pauses.lastOrNull()?.takeIf { it.endedAtEpochMillis == null }?.startedAtEpochMillis

    /** Time hiking at [nowEpochMillis]: since the start, less every pause. */
    fun activeMillisAt(nowEpochMillis: Long): Long {
        val end = maxOf(nowEpochMillis, startedAtEpochMillis)
        val paused = pauses.sumOf { pause ->
            val pauseEnd = minOf(pause.endedAtEpochMillis ?: end, end)
            (pauseEnd - pause.startedAtEpochMillis).coerceAtLeast(0L)
        }
        return (end - startedAtEpochMillis - paused).coerceAtLeast(0L)
    }

    /**
     * The point [fix] becomes if the recording rules keep it at [nowEpochMillis], or `null`.
     * Changes nothing: the caller journals the point, then [apply]s it.
     */
    fun admit(fix: LocationFix, nowEpochMillis: Long): RecordingPoint? {
        val kept = !isPaused &&
            window.admits(fix.timestampEpochMillis) &&
            RecordingFixPolicy.accepts(
                fix = fix,
                afterPrevious = lastKept,
                motionState = RecordingMotionState.UNKNOWN,
                nowEpochMillis = nowEpochMillis
            )
        return if (!kept) {
            null
        } else {
            // Kept only when it reads back by the journal's and the phone's own rule.
            RecordingPoint(
                latitude = fix.latitude,
                longitude = fix.longitude,
                timestampEpochMillis = fix.timestampEpochMillis,
                horizontalAccuracyMeters = fix.horizontalAccuracyMeters,
                elevationMeters = AltitudePolicy.trustedAltitude(fix.elevationMeters, fix.verticalAccuracyMeters),
                courseDegrees = LocationFixPolicy.course(fix),
                speedMps = fix.speedMps?.takeIf { it.isFinite() && it >= 0.0 },
                flags = if (resumesAfterPause) RecordingPointFlags.RESUMED else RecordingPointFlags.NONE
            ).takeIf(WatchWalk::isValidPoint)
        }
    }

    /**
     * [now] when the journal has to be told of it: the watch's wall clock was changed since the last
     * mark it holds. After a restart of the watch the time away is measured on the wall clock from
     * that mark, and would otherwise count the change in. `null` while the mark still holds, so a
     * walk's thousands of points do not each carry one.
     */
    fun newsOfClock(now: HikeClockMark): HikeClockMark? = now.takeIf {
        val known = clockMark
        known == null || abs(it.wallAheadMillis - known.wallAheadMillis) >= CLOCK_CHANGE_MILLIS
    }

    /** The entry that pauses the walk at [atEpochMillis], or `null` when it is already paused. */
    fun pauseEntry(atEpochMillis: Long): WatchJournalEntry.Paused? =
        if (isPaused) null else WatchJournalEntry.Paused(maxOf(atEpochMillis, lastRecordedAtEpochMillis))

    /** The entry that resumes the walk at [atEpochMillis], or `null` when it is not paused. */
    fun resumeEntry(atEpochMillis: Long, clockMark: HikeClockMark? = null): WatchJournalEntry.Resumed? =
        if (isPaused) WatchJournalEntry.Resumed(maxOf(atEpochMillis, lastRecordedAtEpochMillis), clockMark) else null

    /**
     * What carries a walk on after the process died at [nowEpochMillis]: the time since the journal
     * last recorded anything becomes a pause, so the ground covered meanwhile is a break and the
     * clock does not count it. A walk that was paused stays paused.
     */
    fun continueEntries(nowEpochMillis: Long, clockMark: HikeClockMark? = null): List<WatchJournalEntry> =
        if (isPaused) {
            emptyList()
        } else {
            listOf(
                WatchJournalEntry.Paused(lastRecordedAtEpochMillis),
                WatchJournalEntry.Resumed(maxOf(nowEpochMillis, lastRecordedAtEpochMillis), clockMark)
            )
        }

    /**
     * Applies an entry the journal holds. Answers `false`, changing nothing, for one that does not
     * follow from what came before (a second start, a pause while paused, a point while paused or
     * from before the walk last resumed), which a replay skips.
     *
     * A record the journal could not read ([WatchJournalEntry.Unreadable]) costs that record alone.
     * A pause whose own record was lost is known from its resume, and a resume whose own record was
     * lost from the point after it, which says it resumed. The point after a lost record is always a
     * break in the line ([WatchWalk.breakAt]): what was lost may have been a pause.
     */
    fun apply(entry: WatchJournalEntry): Boolean = when (entry) {
        is WatchJournalEntry.Began -> false
        is WatchJournalEntry.Point -> applyPoint(entry.point).also { applied ->
            if (applied) clockMark = entry.clockMark ?: clockMark
        }
        is WatchJournalEntry.Paused -> if (isPaused || entry.atEpochMillis < lastRecordedAtEpochMillis) {
            false
        } else {
            pauses += RecordingPauseInterval(startedAtEpochMillis = entry.atEpochMillis)
            lastRecordedAtEpochMillis = entry.atEpochMillis
            true
        }
        is WatchJournalEntry.Resumed -> applyResumed(entry.atEpochMillis).also { applied ->
            if (applied) clockMark = entry.clockMark ?: clockMark
        }
        WatchJournalEntry.Unreadable -> {
            gapPending = true
            true
        }
    }

    private fun applyResumed(atEpochMillis: Long): Boolean {
        if (!isPaused && gapPending && atEpochMillis >= lastRecordedAtEpochMillis) {
            // Its pause was the record that did not read: the walk stood still from its last record.
            pauses += RecordingPauseInterval(startedAtEpochMillis = lastRecordedAtEpochMillis)
        }
        val open = pauses.lastOrNull()
        return if (!isPaused || open == null || atEpochMillis < open.startedAtEpochMillis) {
            false
        } else {
            pauses[pauses.lastIndex] = open.copy(endedAtEpochMillis = atEpochMillis)
            window.reopen(atEpochMillis)
            lastKept = null
            resumesAfterPause = true
            lastRecordedAtEpochMillis = atEpochMillis
            true
        }
    }

    private fun applyPoint(point: RecordingPoint): Boolean {
        if (!WatchWalk.isValidPoint(point)) return false
        if (isPaused && (gapPending || point.hasFlag(RecordingPointFlags.RESUMED))) {
            // Its resume was a record that did not read: the walk resumed no later than this point.
            applyResumed(maxOf(point.timestampEpochMillis, pausedAtEpochMillis ?: point.timestampEpochMillis))
        }
        val previous = recorded.lastOrNull()
        val follows = !isPaused &&
            window.admits(point.timestampEpochMillis) &&
            (previous == null || point.timestampEpochMillis > previous.timestampEpochMillis)
        if (follows) {
            val kept = keptAs(point, previous)
            recorded += kept
            accumulator.append(kept)
            lastKept = kept
            resumesAfterPause = false
            gapPending = false
            lastRecordedAtEpochMillis = maxOf(lastRecordedAtEpochMillis, kept.timestampEpochMillis)
        }
        return follows
    }

    /**
     * [point] as the walk keeps it: a break in the line after a pause, or after a lost record.
     */
    private fun keptAs(point: RecordingPoint, previous: RecordingPoint?): RecordingPoint = when {
        point.hasFlag(RecordingPointFlags.RESUMED) -> point
        (resumesAfterPause || gapPending) && previous != null -> WatchWalk.breakAt(point)
        else -> point
    }

    /**
     * The stopped walk, ended at [endedAtEpochMillis] (never before the journal's last entry). A
     * walk recovered after the process died ends at [lastRecordedAtEpochMillis], when it was last
     * known to be recording.
     */
    fun finish(endedAtEpochMillis: Long): WatchWalk = WatchWalk(
        id = walkId,
        startedAtEpochMillis = startedAtEpochMillis,
        endedAtEpochMillis = maxOf(endedAtEpochMillis, lastRecordedAtEpochMillis),
        trailName = trailName,
        points = recorded.toList()
    )

    companion object {
        /** Less than this between two marks is the moment between reading two clocks, not a change. */
        private const val CLOCK_CHANGE_MILLIS = 1_000L

        /** A walk that has just begun with [began]: the journal's first entry. */
        fun begin(began: WatchJournalEntry.Began): WatchRecordingSession = WatchRecordingSession(began)

        /**
         * The walk [entries] record, or `null` when they do not start with
         * [WatchJournalEntry.Began]. Entries that do not follow are skipped ([apply]).
         */
        fun replay(entries: List<WatchJournalEntry>): WatchRecordingSession? {
            val began = entries.firstOrNull() as? WatchJournalEntry.Began ?: return null
            val session = WatchRecordingSession(began)
            for (index in 1 until entries.size) session.apply(entries[index])
            return session
        }
    }
}
