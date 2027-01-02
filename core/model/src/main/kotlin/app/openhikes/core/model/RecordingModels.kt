package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * Raw GPS/fused location sample delivered by a location feed before recording fix filtering.
 *
 * @property timestampEpochMillis when the fix was taken, on the hike clock (`HikeClock` in
 * `:core:common`): its elapsed realtime, never the time the satellites gave it, which the device's
 * wall clock may disagree with by minutes.
 * @property elevationMeters the height above sea level, never the one above the WGS84 ellipsoid that
 * Android calls a location's altitude (`SeaLevelHeights`).
 * @property elapsedRealtimeMillis the device's elapsed realtime when the fix was taken, which is
 * what [timestampEpochMillis] is worked out from. A fix waits in queues between the device and an
 * engine, and the clock may be changed meanwhile, so an engine works it out again as it uses the
 * fix (`HikeClock.placed`). `null` for a fix no device stamped.
 * @property locationOffAtElapsedMillis when Location last went off on the phone before this fix, by
 * elapsed realtime, or `null` when it has not. Two fixes that differ in it have a stretch between
 * them that nobody saw. It is on every fix since, not only the first, so none that is dropped or
 * held back on the way takes the word of it along.
 */
data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val timestampEpochMillis: Long,
    val horizontalAccuracyMeters: Double,
    val elevationMeters: Double? = null,
    val verticalAccuracyMeters: Double? = null,
    val courseDegrees: Double? = null,
    val courseAccuracyDegrees: Double? = null,
    val speedMps: Double? = null,
    val elapsedRealtimeMillis: Long? = null,
    val locationOffAtElapsedMillis: Long? = null
) {
    val coordinate: GeoCoordinate
        get() = GeoCoordinate(latitude = latitude, longitude = longitude)

    /** [coordinate], or `null` for a fix whose position is no place on earth: the feed passes those on too. */
    val coordinateOrNull: GeoCoordinate?
        get() = runCatching { coordinate }.getOrNull()

    /**
     * When the fix was taken, only to be compared with another fix of the same boot: by its elapsed
     * realtime, which no change of the wall clock moves, also where nothing holds the hike clock.
     */
    val takenAtMillis: Long
        get() = elapsedRealtimeMillis ?: timestampEpochMillis
}

/**
 * Coarsened motion classification supplied alongside location updates when sensors are available.
 */
enum class RecordingMotionState {
    UNKNOWN,
    STATIONARY,
    PEDESTRIAN,

    /** In or on something: a car, a bus, a bicycle. */
    NON_PEDESTRIAN,

    /**
     * Moving, in a way the sensors cannot name: not a walking cadence, and not known to be a ride
     * (a wheelchair, a pushchair, a phone on a handlebar or in a pack, a scramble). It ends
     * stillness as firmly as a walk does, but says nothing about speed, so a ride is still told by
     * the speed GPS measures.
     */
    MOVING
}

/**
 * Bitmask flags stored on each [RecordingPoint] record inside the crash-safe journal.
 * Earlier journals also used bits 2 and 3. Leave those positions reserved.
 */
object RecordingPointFlags {
    const val NONE = 0
    const val RESUMED = 1 shl 0
    const val NON_PEDESTRIAN = 1 shl 4
    const val INFERRED = 1 shl 5
    const val CARRIED = 1 shl 6

    fun hasFlag(flags: Int, flag: Int): Boolean = (flags and flag) == flag
}

/**
 * Accepted fix persisted to the recording journal and replayed for live metrics, recovery, and save.
 */
@Serializable
data class RecordingPoint(
    val latitude: Double,
    val longitude: Double,
    val timestampEpochMillis: Long,
    val horizontalAccuracyMeters: Double,
    val elevationMeters: Double? = null,
    val courseDegrees: Double? = null,
    val speedMps: Double? = null,
    val flags: Int = RecordingPointFlags.NONE
) {
    val coordinate: GeoCoordinate
        get() = GeoCoordinate(latitude = latitude, longitude = longitude)

    fun hasFlag(flag: Int): Boolean = RecordingPointFlags.hasFlag(flags, flag)

    fun toRouteCoordinate(): RouteCoordinate = RouteCoordinate(
        latitude = latitude,
        longitude = longitude,
        elevationMeters = elevationMeters?.takeIf { it.isFinite() },
        timestampEpochMillis = timestampEpochMillis,
        motion = if (hasFlag(RecordingPointFlags.NON_PEDESTRIAN)) RouteMotion.NON_PEDESTRIAN else null,
        provenance = if (hasFlag(RecordingPointFlags.INFERRED)) RouteProvenance.INFERRED else null,
        boundary = if (hasFlag(RecordingPointFlags.RESUMED)) RouteBoundary.PAUSED else null
    )
}

/**
 * High-level lifecycle state of the live recording engine.
 */
enum class RecordingPhase {
    IDLE,
    RECOVERING,
    WAITING_FOR_FIX,
    RECORDING,
    PAUSED,
    SAVING,
    FAILED;

    val isCapturingFixes: Boolean
        get() = this == WAITING_FOR_FIX || this == RECORDING

    val isStoppable: Boolean
        get() = this == WAITING_FOR_FIX || this == RECORDING || this == PAUSED
}

/**
 * Recoverable or terminal failures surfaced by the live recording engine.
 */
sealed interface RecordingFailure {
    data object LocationDenied : RecordingFailure

    data object PreciseLocationRequired : RecordingFailure

    /**
     * Location updates could not be registered with the platform (no usable provider or the
     * platform refused registration), distinct from a registered receiver waiting for signal.
     */
    data object LocationUnavailable : RecordingFailure

    /**
     * Android would not let the location service run for a recording just begun, with nothing in it
     * yet, or something unforeseen kept it from beginning. No recording is left of it, and trying
     * again starts one.
     */
    data object StartRefused : RecordingFailure

    /**
     * Android would not let the location service run for a Resume: the recording is
     * [RecordingPhase.PAUSED], as it was, and can be resumed again.
     */
    data object ResumeRefused : RecordingFailure

    /**
     * Android would not let the location service run for a recording that took over the ground a walk
     * had covered: it is [RecordingPhase.PAUSED], with that ground, and can be resumed. Unlike after a
     * refused Resume, nobody had paused, and the walk is over.
     */
    data object TakeOverRefused : RecordingFailure

    data object TooShort : RecordingFailure

    /**
     * The recording could not be written; [isPhoneFull] when that is because no storage is left.
     * [failedStop] tells a Stop that could not be written, which trying again repeats, from a
     * recording that broke off (`null`), which trying again resumes.
     */
    data class Storage(
        val detail: String,
        val isPhoneFull: Boolean = false,
        val failedStop: FailedRecordingStop? = null
    ) : RecordingFailure

    data class Save(val detail: String) : RecordingFailure

    /**
     * A discard that could not delete the session’s journal or draft. The session keeps its id so
     * the same discard can be retried, and is never reported as discarded until both are gone.
     */
    data class Discard(val detail: String) : RecordingFailure
}

/**
 * A Stop that could not be written: the name it was given, as it took it (both `null` when it showed
 * none), and when on the hike clock it was asked for, which is when the hike ended.
 */
data class FailedRecordingStop(val customName: String?, val offeredTitle: String?, val endedAtEpochMillis: Long)

/**
 * Closed or currently open pause interval persisted inside [TrackJournalMetadata]. [isByHiker] when the
 * hiker asked for it, or for one that had begun by itself to stay.
 */
@Serializable
data class RecordingPauseInterval(
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long? = null,
    val isByHiker: Boolean = false
) {
    val isOpen: Boolean
        get() = endedAtEpochMillis == null

    fun contains(epochMillis: Long): Boolean =
        epochMillis > startedAtEpochMillis && (endedAtEpochMillis == null || epochMillis < endedAtEpochMillis)
}

/** These pauses with one open: a new one from [atEpochMillis], or the one open already, [byHiker] if so asked. */
fun List<RecordingPauseInterval>.withPauseOpenAt(atEpochMillis: Long, byHiker: Boolean): List<RecordingPauseInterval> {
    val open = lastOrNull()?.takeIf { it.isOpen }
    return when {
        open == null -> this + RecordingPauseInterval(startedAtEpochMillis = atEpochMillis, isByHiker = byHiker)
        byHiker -> dropLast(1) + open.copy(isByHiker = true)
        else -> this
    }
}

fun List<RecordingPauseInterval>.withPauseClosedAt(atEpochMillis: Long): List<RecordingPauseInterval> {
    val open = lastOrNull()?.takeIf { it.isOpen } ?: return this
    return dropLast(1) + open.copy(endedAtEpochMillis = atEpochMillis)
}

/**
 * JSON sidecar metadata describing an active or crashed recording session.
 */
@Serializable
data class TrackJournalMetadata(
    val sessionId: String,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long? = null,
    val lastUpdatedAtEpochMillis: Long,
    val pausedIntervals: List<RecordingPauseInterval> = emptyList(),
    val title: String? = null,
    val customName: String? = null,
    /**
     * When the session was saved into the hike library, written just before the journal is
     * deleted: a journal that outlives its deletion is then let go of, never saved a second time.
     */
    val savedAtEpochMillis: Long? = null,
    /**
     * When the session was intentionally discarded, written just before its journal files are
     * deleted: a journal that outlives a failed cleanup is then let go of, never resurrected.
     */
    val discardedAtEpochMillis: Long? = null,
    /**
     * `true` only while a brand-new `TrackJournal.start` is writing its initial pair of files,
     * before the session is committed: a process death in that window is cleaned up rather than
     * treated as an incomplete recording.
     */
    val isStarting: Boolean = false,
    /** File offset of the next fix after a torn record was removed during recovery. */
    val tornTailBreakOffset: Long? = null,
    /**
     * The hike clock when this was last written, for a recovery to carry on; `null` in a journal
     * written before it was kept.
     */
    val clockMark: HikeClockMark? = null,
    /**
     * How many pauses and resumes this has taken in, which tells what was written later whatever the
     * clock says; `0` in a journal written before they were counted.
     */
    val boundaryCount: Int = 0
) {
    /**
     * Whether this metadata proves the journal no longer holds an unsaved recording (already saved,
     * intentionally discarded, or an interrupted brand-new start that never committed).
     */
    val isSettled: Boolean
        get() = savedAtEpochMillis != null || discardedAtEpochMillis != null || isStarting

    val isPaused: Boolean
        get() = pausedIntervals.lastOrNull()?.isOpen == true

    val isPausedByHiker: Boolean
        get() = isPaused && pausedIntervals.last().isByHiker

    /** With a pause open since [atEpochMillis]; one that is open already goes on, [byHiker] from now on if so. */
    fun pausedFrom(atEpochMillis: Long, byHiker: Boolean): TrackJournalMetadata = copy(
        pausedIntervals = pausedIntervals.withPauseOpenAt(atEpochMillis, byHiker),
        endedAtEpochMillis = null,
        customName = null,
        boundaryCount = boundaryCount + 1
    )

    /** With the recording going on from [atEpochMillis], from a pause or after a stop. */
    fun goingOnFrom(atEpochMillis: Long): TrackJournalMetadata = copy(
        pausedIntervals = pausedIntervals.withPauseClosedAt(atEpochMillis),
        endedAtEpochMillis = null,
        customName = null,
        boundaryCount = boundaryCount + 1
    )
}

/**
 * Decoded journal session returned during crash recovery and final save preparation.
 */
data class TrackJournalSession(
    val metadata: TrackJournalMetadata,
    val points: List<RecordingPoint>,
    val sharePlaces: List<GpxWaypoint>? = null
) {
    /** The latest time the session has stored: nothing recorded after it may be earlier. */
    val lastStoredAtEpochMillis: Long
        get() = listOfNotNull(
            metadata.lastUpdatedAtEpochMillis,
            metadata.endedAtEpochMillis,
            metadata.pausedIntervals.lastOrNull()?.let { it.endedAtEpochMillis ?: it.startedAtEpochMillis },
            points.maxOfOrNull { it.timestampEpochMillis }
        ).max()
}

/**
 * Summary of an interrupted recording surfaced when user confirmation is needed after relaunch.
 */
data class RecordingRecoverySummary(
    val startedAtEpochMillis: Long,
    val lastUpdatedAtEpochMillis: Long,
    val distanceMeters: Double,
    val pointCount: Int
)

/**
 * Outcome of automatic crash recovery at startup.
 */
sealed interface RecordingRecoveryState {
    data object Absent : RecordingRecoveryState

    data object Resumed : RecordingRecoveryState

    data class NeedsDecision(val summary: RecordingRecoverySummary) : RecordingRecoveryState
}

/**
 * Action chosen when the user taps Stop on an active recording.
 */
enum class RecordingStopStep {
    ASK_NAME,
    CONFIRM_DISCARD,
    END_EMPTY;

    companion object {
        fun resolve(hasDrawableLeg: Boolean, holdsKeepsakes: Boolean): RecordingStopStep = when {
            hasDrawableLeg -> ASK_NAME
            holdsKeepsakes -> CONFIRM_DISCARD
            else -> END_EMPTY
        }
    }
}

/**
 * Live metrics emitted on each accepted fix for leaf UI subscribers.
 */
data class RecordingStatsSnapshot(
    val distanceMeters: Double = 0.0,
    val recordedDurationSeconds: Double = 0.0,
    val movingSeconds: Double = 0.0,
    val elevationGainMeters: Double? = null,
    val elevationLossMeters: Double? = null,
    val averageSpeedMps: Double? = null,
    val recentSpeedMps: Double? = null,
    val isStationary: Boolean = false,
    val horizontalAccuracyMeters: Double? = null,
    val pointCount: Int = 0,
    val segments: List<RouteSegment> = emptyList(),
    val currentTrail: RecordingTrailContext? = null,
    val isCurrentTrailStale: Boolean = false,
    val dominantTrailName: String? = null
)

/**
 * Live recorded track geometry pushed to the map surface independently of coarse session state.
 *
 * Completed prefixes are stored in immutable [sealedChunks] and shared across snapshots, while
 * recent appends and live trail-matching revisions update only [tail]. Consumers on hot paths
 * should read [sealedChunks], [tail], [pointCount], [lastCoordinate], and [revision] rather than
 * flattening [points].
 *
 * Equality is constant-time for snapshots built by [RecordingTraceBuilder]: two of them are equal
 * when they carry the same [revision]. Snapshots built from a flat point list compare by content.
 * The two kinds are never equal to each other unless both are empty, which keeps equality
 * transitive and consistent with [hashCode].
 */
class RecordingTraceSnapshot private constructor(
    val hikeId: HikeId?,
    val tintHex: String,
    val sealedChunks: List<RecordingTraceChunk>,
    val tail: RecordingTraceChunk,
    val pointCount: Int,
    val lastCoordinate: GeoCoordinate?,
    val sealedRevision: Long,
    val revision: Long
) {
    constructor(
        hikeId: HikeId? = null,
        points: List<RouteCoordinate> = emptyList(),
        tintHex: String = RouteTint.DEFAULT_HEX
    ) : this(
        hikeId = hikeId,
        tintHex = tintHex,
        sealedChunks = emptyList(),
        tail = if (points.isEmpty()) {
            RecordingTraceChunk.Empty
        } else {
            RecordingTraceChunk.from(id = 0L, points = points.toList(), anchor = null)
        },
        pointCount = points.size,
        lastCoordinate = points.lastOrNull()?.coordinate,
        sealedRevision = 0L,
        revision = EXPLICIT_POINTS_REVISION
    )

    /** Whether this snapshot came from a [RecordingTraceBuilder] and so compares by [revision]. */
    val isRevisioned: Boolean
        get() = revision != EXPLICIT_POINTS_REVISION

    private val usesExplicitPointsEquality: Boolean
        get() = !isRevisioned

    val points: List<RouteCoordinate> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (sealedChunks.isEmpty()) {
            tail.points
        } else {
            val flattened = ArrayList<RouteCoordinate>(pointCount)
            for (chunk in sealedChunks) {
                flattened.addAll(chunk.points)
            }
            flattened.addAll(tail.points)
            flattened
        }
    }

    fun copy(
        hikeId: HikeId? = this.hikeId,
        points: List<RouteCoordinate> = this.points,
        tintHex: String = this.tintHex
    ): RecordingTraceSnapshot = RecordingTraceSnapshot(
        hikeId = hikeId,
        points = points,
        tintHex = tintHex
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RecordingTraceSnapshot) return false
        if (hikeId != other.hikeId || tintHex != other.tintHex || pointCount != other.pointCount) {
            return false
        }
        if (pointCount == 0) return true
        if (usesExplicitPointsEquality != other.usesExplicitPointsEquality) return false
        return if (usesExplicitPointsEquality) {
            points == other.points
        } else {
            revision == other.revision && sealedRevision == other.sealedRevision
        }
    }

    override fun hashCode(): Int {
        var result = hikeId?.hashCode() ?: 0
        result = 31 * result + tintHex.hashCode()
        result = 31 * result + pointCount
        if (pointCount > 0) {
            result = if (!usesExplicitPointsEquality) {
                31 * (31 * result + revision.hashCode()) + sealedRevision.hashCode()
            } else {
                31 * result + points.hashCode()
            }
        }
        return result
    }

    companion object {
        private const val EXPLICIT_POINTS_REVISION = -1L

        fun chunked(
            hikeId: HikeId?,
            tintHex: String = RouteTint.DEFAULT_HEX,
            sealedChunks: List<RecordingTraceChunk>,
            tail: RecordingTraceChunk,
            pointCount: Int,
            sealedRevision: Long,
            revision: Long
        ): RecordingTraceSnapshot = RecordingTraceSnapshot(
            hikeId = hikeId,
            tintHex = tintHex,
            sealedChunks = sealedChunks,
            tail = tail,
            pointCount = pointCount,
            lastCoordinate = tail.lastPoint?.coordinate ?: sealedChunks.lastOrNull()?.lastPoint?.coordinate,
            sealedRevision = sealedRevision,
            revision = revision
        )
    }
}
