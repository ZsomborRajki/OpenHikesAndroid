package app.openhikes.core.model

import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Compact precomputed trail payload persisted atomically by the app and rendered by the home
 * screen widgets without touching Room or recomputing route matching on widget update threads.
 *
 * Both widgets, Trail and Trail Stats, draw this one payload, and neither works a figure out for
 * itself: what a widget shows is in here.
 *
 * [elevationProfileMeters] and [elevationProfilePauseIndices] are the route's heights at even steps
 * of its length and the steps a pause arrives at ([ElevationProfileSketch]), drawn by the Trail
 * Stats widget's elevation profile. Both are optional so a payload written before they existed still
 * decodes; the next rewrite of the trail fills them in.
 */
data class SharedTrailSnapshot(
    val hikeId: HikeId,
    val title: String,
    val tintHex: String,
    val totalDistanceMeters: Double,
    val polyline: List<GeoCoordinate>,
    val pauseIndices: List<Int> = emptyList(),
    val elevationLowMeters: Double? = null,
    val elevationHighMeters: Double? = null,
    val elevationGainMeters: Double? = null,
    val elevationLossMeters: Double? = null,
    val elevationProfileMeters: List<Double>? = null,
    val elevationProfilePauseIndices: List<Int>? = null,
    val liveFix: LiveFix? = null,
    val walk: Walk? = null,
    val updatedAtEpochMillis: Long,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    /** Original pause-aware distances at retained polyline vertices, present on new snapshots. */
    val polylineDistancesMeters: List<Double>? = null,
    /** The full route revision behind the distance axis, including points omitted by decimation. */
    val routeRevision: String? = null
) {
    /**
     * Walk progress snapshot for a trail currently being followed.
     *
     * [ascentLeftMeters] is what the line still climbs between where the walk last matched and the
     * end it is going for: the climb [secondsLeft] is timed from, as the hiker will meet it, so a
     * walk heading back down the route has the route's descents ahead of it as its climb. `null`
     * with no heights there, and from a writer that sent none.
     */
    data class Walk(
        val state: State,
        val coveredFraction: Double,
        val furthestDistanceMeters: Double,
        val activeSeconds: Double,
        val startedAtEpochMillis: Long,
        val secondsLeft: Double? = null,
        val metersLeft: Double? = null,
        val ascentLeftMeters: Double? = null,
        /** The walk's decided direction, absent before a decision or in an older snapshot. */
        val direction: TrailWalkDirection? = null
    ) {
        enum class State(val storageKey: String) {
            ACTIVE("active"),
            PAUSED("paused"),
            FINISHED("finished");

            companion object {
                fun fromStorageKey(key: String): State? = entries.firstOrNull { it.storageKey == key }
            }
        }
    }

    /**
     * Latest route-matched live position along the trail, carrying the trail profile's elevation
     * at the matched distance so the widget agrees with the in-app elevation chart.
     */
    data class LiveFix(
        val coordinate: GeoCoordinate,
        val distanceAlongRouteMeters: Double,
        val offRouteMeters: Double,
        val timestampEpochMillis: Long,
        val elevationMeters: Double? = null
    )

    val runs: TrailRuns
        get() = TrailRuns(pointCount = polyline.size, pauseIndices = pauseIndices)

    /**
     * Whether this payload's heights stand for none: the route's lowest and highest are both exactly
     * zero, so every height it has is. A widget states none of them, as it states none for a route
     * with no heights at all: not the lowest and the highest, not the height the hiker is at, and no
     * profile (see [TrailStatsFigures] and [TrailWidgetPolicy.trailMetrics]).
     *
     * A point with no altitude has no height ([RouteCoordinate.elevationMeters] is `null`: a fix
     * that reported none, or none to trust, and a GPX point with no `<ele>`), so most routes without
     * altitude never get here. But some sources write zero for "no altitude": an emulator, a mock
     * location app, a logger that writes `<ele>0</ele>`. A single zero cannot be told from sea level;
     * a recorded or logged route can. A walk on a real coast is measured by GPS or a barometer, whose
     * heights wander by a meter or more from fix to fix, so its lowest and highest are never both
     * exactly zero and it keeps its heights.
     *
     * **Known cost: real zeros from the app's own elevation source are left out too.** That source
     * answers exactly zero for a square it marks as sea, so a route drawn in Trail Maker, or given
     * its heights by the elevation fetch, wholly over tidal flats, a sandbar or a beach the elevation
     * data calls sea has every height a real zero, and the widgets state none of them, while hike
     * detail and the share card draw them as a level 0 m. Nothing stored with a hike says where its
     * heights came from, so neither this payload nor the hike it is built from can tell those zeros
     * from a file's or a fix's. Whether an all-zero track from a file or mock fixes should count as
     * having no heights where the heights come in, so that every screen and the elevation fetch
     * agree, is issue #375; until it is decided, the rule lives here, in the widgets alone.
     */
    val hasPlaceholderHeights: Boolean
        get() = elevationHighMeters == 0.0 && (elevationLowMeters ?: 0.0) == 0.0

    /**
     * Fraction of the route completed by position alone, clamped to `[0, 1]`, or `null` when there
     * is no live fix or no positive finite route length.
     */
    val fractionComplete: Double?
        get() {
            val fix = liveFix ?: return null
            if (!totalDistanceMeters.isFinite() || totalDistanceMeters <= 0.0) return null
            if (!fix.distanceAlongRouteMeters.isFinite()) return null
            return (fix.distanceAlongRouteMeters / totalDistanceMeters).coerceIn(0.0, 1.0)
        }

    /**
     * Remaining distance to the target end of the trail: the active walk's own directed distance
     * left when walking, otherwise distance from [liveFix] to the stored route end.
     */
    val remainingDistanceMeters: Double?
        get() {
            val fix = liveFix ?: return null
            val walkRemaining = walk?.metersLeft?.takeIf { it.isFinite() }
            if (walkRemaining != null) return walkRemaining.coerceAtLeast(0.0)
            if (!totalDistanceMeters.isFinite() || !fix.distanceAlongRouteMeters.isFinite()) return null
            return (totalDistanceMeters - fix.distanceAlongRouteMeters).coerceAtLeast(0.0)
        }

    /**
     * Progress bar fraction: walk coverage while a walk is underway, otherwise [fractionComplete],
     * or `null` when neither is present.
     */
    val progressFraction: Double?
        get() = walk?.coveredFraction?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: fractionComplete

    /**
     * Whether this snapshot carries the same persisted trail content (identity, title, tint,
     * geometry and its revision, elevation metrics and profile, and schema version) as [other],
     * ignoring live walk state and snapshot write timestamps.
     */
    fun hasSameTrailContent(other: SharedTrailSnapshot): Boolean = copy(
        liveFix = null,
        walk = null,
        updatedAtEpochMillis = 0L
    ) == other.copy(
        liveFix = null,
        walk = null,
        updatedAtEpochMillis = 0L
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        /**
         * Builds a compact [SharedTrailSnapshot] from a full [hike] and optional precomputed
         * [profile], decimating the polyline while keeping pause boundaries intact.
         */
        fun fromHike(
            hike: Hike,
            updatedAtEpochMillis: Long,
            profile: RouteProfile? = null,
            liveFix: LiveFix? = null,
            walk: Walk? = null
        ): SharedTrailSnapshot {
            val resolvedProfile = profile ?: RouteProfile.from(hike.route)
            val decimated = TrailWidgetLineDecimator.decimate(hike.route)
            val elevation = resolvedProfile.elevation
            val sketch = ElevationProfileSketch.of(resolvedProfile)
            return SharedTrailSnapshot(
                hikeId = hike.id,
                title = hike.displayTitle,
                tintHex = hike.tintHex,
                totalDistanceMeters = resolvedProfile.totalDistanceMeters,
                polyline = decimated.polyline,
                pauseIndices = decimated.pauseIndices,
                elevationLowMeters = elevation.lowMeters,
                elevationHighMeters = elevation.highMeters,
                elevationGainMeters = elevation.gainMeters,
                elevationLossMeters = elevation.lossMeters,
                elevationProfileMeters = sketch.meters.takeIf { it.isNotEmpty() },
                elevationProfilePauseIndices = sketch.pauseIndices.takeIf { it.isNotEmpty() },
                liveFix = liveFix,
                walk = walk,
                updatedAtEpochMillis = updatedAtEpochMillis,
                polylineDistancesMeters = decimated.sourceIndices.map { resolvedProfile.distances[it] },
                routeRevision = TrailWalkRecord.routeRevision(hike.route)
            )
        }
    }
}

/**
 * Compact live recording payload persisted atomically by the recording engine so the widget and
 * Quick Settings tile stay in sync without touching the track journal on render threads.
 *
 * [elapsedSeconds] is the recording's own clock at [updatedAtEpochMillis], the figure the recording
 * screen shows (`RecordingController.elapsedSeconds()`). It is carried rather than taken off
 * [startedAtEpochMillis] because the recorder counts on the monotonic clock: a wall-clock
 * correction mid-hike moves the two dates apart and leaves this where it was. `null` from a writer
 * that sent none; read it through [recordedSeconds], which falls back on the dates.
 */
data class SharedRecordingSnapshot(
    val sessionId: String,
    val startedAtEpochMillis: Long,
    val distanceMeters: Double,
    val pointCount: Int,
    val polyline: List<GeoCoordinate>,
    val pauseIndices: List<Int> = emptyList(),
    val elevationGainMeters: Double? = null,
    val averageSpeedMps: Double? = null,
    val elapsedSeconds: Double? = null,
    val isCapturingFixes: Boolean = true,
    val updatedAtEpochMillis: Long,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    val runs: TrailRuns
        get() = TrailRuns(pointCount = polyline.size, pauseIndices = pauseIndices)

    /**
     * How long the recording had been running when this was written: [elapsedSeconds], or the time
     * between the two dates from a writer that sent none. Never negative.
     */
    val recordedSeconds: Double
        get() {
            val carried = elapsedSeconds?.takeIf { it.isFinite() }
            val fromDates = (updatedAtEpochMillis - startedAtEpochMillis) / MILLIS_PER_SECOND
            return max(0.0, carried ?: fromDates)
        }

    /**
     * Where a clock that reads [recordedSeconds] at [updatedAtEpochMillis] started from. The session's
     * clock runs through a pause, as the recording screen's does, so the clock at any later moment is
     * that moment less this.
     */
    val clockStartEpochMillis: Long
        get() = updatedAtEpochMillis - (recordedSeconds * MILLIS_PER_SECOND).roundToLong()

    /** The recording's clock at [nowEpochMillis], never behind the figure this was written with. */
    fun clockSecondsAt(nowEpochMillis: Long): Double =
        max(recordedSeconds, (nowEpochMillis - clockStartEpochMillis) / MILLIS_PER_SECOND)

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        private const val MILLIS_PER_SECOND = 1_000.0
    }
}

/**
 * Single temperature reading published for widgets alongside what subject it describes so a
 * placed widget never displays another mountain's or another valley's temperature.
 *
 * Stored in canonical Celsius so persisted files never depend on the active display unit.
 */
data class SharedWeatherReading(
    val temperatureCelsius: Double,
    val capturedAtEpochMillis: Long,
    val subject: Subject,
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    /**
     * Identity-only weather subject reduced to what a widget can match against what it draws.
     */
    sealed interface Subject {
        data object Hiker : Subject

        data class Trail(val hikeId: HikeId) : Subject

        data object Place : Subject
    }

    /**
     * Reading age clamped at zero so a provider clock slightly ahead of the device never reads negative.
     */
    fun ageMillis(nowEpochMillis: Long): Long = (nowEpochMillis - capturedAtEpochMillis).coerceAtLeast(0L)

    val expiresAtEpochMillis: Long
        get() = capturedAtEpochMillis + MAXIMUM_AGE_MILLIS

    fun isExpired(nowEpochMillis: Long): Boolean = ageMillis(nowEpochMillis) >= MAXIMUM_AGE_MILLIS

    fun isAboutTrail(hikeId: HikeId): Boolean = subject == Subject.Trail(hikeId)

    val isAboutHiker: Boolean
        get() = subject == Subject.Hiker

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MAXIMUM_AGE_MILLIS = 3L * 60L * 60L * 1_000L

        /**
         * Creates a [SharedWeatherReading], rejecting non-finite temperatures at the source.
         */
        fun create(temperatureCelsius: Double, capturedAtEpochMillis: Long, subject: Subject): SharedWeatherReading? =
            if (temperatureCelsius.isFinite()) {
                SharedWeatherReading(
                    temperatureCelsius = temperatureCelsius,
                    capturedAtEpochMillis = capturedAtEpochMillis,
                    subject = subject
                )
            } else {
                null
            }
    }
}

/**
 * Reduces a [WeatherSubject] to its widget-matching identity.
 */
fun WeatherSubject.toSharedWidgetSubject(): SharedWeatherReading.Subject = when (this) {
    is WeatherSubject.Me -> SharedWeatherReading.Subject.Hiker
    is WeatherSubject.Trail -> SharedWeatherReading.Subject.Trail(hikeId)
    is WeatherSubject.Place -> SharedWeatherReading.Subject.Place
}

/**
 * Whether a transition into this badge state should be written to the shared widget weather store.
 *
 * [WeatherBadgeState.Loading] holds the previous corner value while the network fetch is in flight.
 */
val WeatherBadgeState.publishesToWidget: Boolean
    get() = this !is WeatherBadgeState.Loading

/**
 * Converts a [WeatherBadgeState] to a [SharedWeatherReading], returning `null` when unavailable or idle.
 */
fun WeatherBadgeState.toSharedWeatherReading(): SharedWeatherReading? = when (this) {
    is WeatherBadgeState.Reading -> SharedWeatherReading.create(
        temperatureCelsius = snapshot.temperatureCelsius,
        capturedAtEpochMillis = snapshot.capturedAtEpochMillis,
        subject = subject.toSharedWidgetSubject()
    )
    WeatherBadgeState.Idle,
    is WeatherBadgeState.Loading,
    is WeatherBadgeState.Unavailable -> null
}
