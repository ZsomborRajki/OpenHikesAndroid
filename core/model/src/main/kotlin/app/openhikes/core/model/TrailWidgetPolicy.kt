package app.openhikes.core.model

import kotlin.math.min

/**
 * Responsive widget layout tiers matching Android home screen footprints (2x2 compact, 4x2 medium,
 * 4x4+ large) with shared stroke widths, paddings, and stat-chip limits.
 */
enum class TrailWidgetSizeClass(val metricLimit: Int, val routeLineWidthDp: Float, val paddingDp: Int) {
    COMPACT(metricLimit = 2, routeLineWidthDp = 3f, paddingDp = 12),
    MEDIUM(metricLimit = 3, routeLineWidthDp = 4f, paddingDp = 14),
    LARGE(metricLimit = 3, routeLineWidthDp = 4f, paddingDp = 14);

    companion object {
        const val MEDIUM_MIN_WIDTH_DP = 240f
        const val LARGE_MIN_HEIGHT_DP = 240f

        fun fromDimensionsDp(widthDp: Float, heightDp: Float): TrailWidgetSizeClass = when {
            widthDp >= MEDIUM_MIN_WIDTH_DP && heightDp >= LARGE_MIN_HEIGHT_DP -> LARGE
            widthDp >= MEDIUM_MIN_WIDTH_DP -> MEDIUM
            else -> COMPACT
        }
    }
}

/**
 * The figures the trail widgets draw: the Trail widget's chips in its top-end corner, and the Trail
 * Stats widget's grid ([TrailStatsFigures]).
 */
enum class TrailWidgetMetricKind {
    ASCENT,
    ASCENT_LEFT,
    AVERAGE_SPEED,
    CURRENT_ELEVATION,
    DESCENT,
    DISTANCE,
    ELAPSED,
    HIGH_POINT,
    LENGTH,
    LOW_POINT,
    POINTS
}

/**
 * Unformatted numeric metric selected for a widget chip; presentation layers format [rawValue]
 * once using the active display unit and locale.
 */
data class TrailWidgetMetricCandidate(val kind: TrailWidgetMetricKind, val rawValue: Double)

/**
 * Public `openhikes://` URI contract that exported `MainActivity` accepts from anyone: home screen
 * widgets, launcher hike shortcuts, and the Assistant capabilities in `shortcuts.xml`.
 *
 * Intentionally limited to read-only navigation targets (`openhikes://hike/<id>` and
 * `openhikes://recording`) and to questions put on screen (`openhikes://recording/ask-start` and
 * `openhikes://recording/ask-stop`), so an untrusted caller can never start, stop, or discard a
 * recording: every change waits for the hiker's own tap. Commands that act go through the
 * non-exported Quick Settings trampoline instead.
 */
object TrailWidgetDeepLink {
    const val SCHEME = "openhikes"
    private const val HIKE_HOST = "hike"
    private const val RECORDING_HOST = "recording"
    private const val ASK_START_PATH = "/ask-start"
    private const val ASK_STOP_PATH = "/ask-stop"

    sealed interface Destination {
        data class Hike(val hikeId: HikeId) : Destination

        data object Recording : Destination

        /**
         * Shows where a Start would begin: the question about ending a followed trail, or the
         * recording screen with its own Start button. Never starts anything by itself.
         */
        data object AskToStartRecording : Destination

        /**
         * Opens the recording screen with Stop's question up when the recorder has one to ask.
         * Never ends or discards a recording by itself.
         */
        data object AskToStopRecording : Destination
    }

    fun hikeUri(hikeId: HikeId): String = "$SCHEME://$HIKE_HOST/${hikeId.value}"

    fun recordingUri(): String = "$SCHEME://$RECORDING_HOST"

    fun askToStartRecordingUri(): String = "$SCHEME://$RECORDING_HOST$ASK_START_PATH"

    fun askToStopRecordingUri(): String = "$SCHEME://$RECORDING_HOST$ASK_STOP_PATH"

    fun uriFor(destination: Destination): String = when (destination) {
        is Destination.Hike -> hikeUri(destination.hikeId)
        Destination.Recording -> recordingUri()
        Destination.AskToStartRecording -> askToStartRecordingUri()
        Destination.AskToStopRecording -> askToStopRecordingUri()
    }

    fun parse(uriString: String?): Destination? {
        val prefix = "$SCHEME://"
        if (uriString.isNullOrBlank() || !uriString.startsWith(prefix)) return null
        val remainder = uriString.removePrefix(prefix)
        val slashIndex = remainder.indexOf('/')
        val host = if (slashIndex >= 0) remainder.substring(0, slashIndex) else remainder
        val rawPath = if (slashIndex >= 0) remainder.substring(slashIndex) else ""
        val path = rawPath.substringBefore('?').substringBefore('#')
        return when (host) {
            HIKE_HOST -> {
                val id = path.removePrefix("/").trim()
                if (id.isEmpty() || '/' in id) null else Destination.Hike(HikeId(id))
            }
            RECORDING_HOST -> when (path) {
                "", "/" -> Destination.Recording
                ASK_START_PATH -> Destination.AskToStartRecording
                ASK_STOP_PATH -> Destination.AskToStopRecording
                else -> null
            }
            else -> null
        }
    }
}

/**
 * Resolved widget render state for a single placed widget at [dateEpochMillis].
 *
 * Enforces total recording takeover (active or paused, pinned or unconfigured), pinned-trail
 * fidelity (never silently substituting the selected trail), and subject/expiry-filtered weather.
 */
data class TrailWidgetEntry(
    val dateEpochMillis: Long,
    val trail: SharedTrailSnapshot?,
    val recording: SharedRecordingSnapshot?,
    val weather: SharedWeatherReading?,
    val isPinnedMissing: Boolean = false
) {
    val deepLink: TrailWidgetDeepLink.Destination?
        get() = when {
            recording != null -> TrailWidgetDeepLink.Destination.Recording
            trail != null -> TrailWidgetDeepLink.Destination.Hike(trail.hikeId)
            else -> null
        }

    fun droppingWeather(atEpochMillis: Long): TrailWidgetEntry = copy(
        dateEpochMillis = atEpochMillis,
        weather = null
    )

    /**
     * When this entry next needs drawing again with nothing new written: see
     * [TrailWidgetPolicy.nextRefreshAt]. A walk's arrival is dropped once it passes, and a walk that
     * stops writing stops reading as live, both at a moment the entry already knows.
     */
    fun nextRefreshAtEpochMillis(): Long = TrailWidgetPolicy.nextRefreshAt(
        afterEpochMillis = dateEpochMillis,
        isCapturingRecording = recording?.isCapturingFixes == true,
        weatherExpiresAtEpochMillis = weather?.expiresAtEpochMillis,
        changesAtEpochMillis = listOfNotNull(trail?.arrivalEpochMillis, trail?.walkLiveUntilEpochMillis)
    )
}

/**
 * Pure widget projection rules shared across Glance rendering, snapshot publishing, and tests.
 */
object TrailWidgetPolicy {
    const val SAFETY_NET_REFRESH_MILLIS = 6L * 60L * 60L * 1_000L
    const val RECORDING_REFRESH_MILLIS = 20L * 60L * 1_000L

    /**
     * The longest a recording capturing fixes goes without its widget snapshot being written, when
     * the minute the widgets otherwise follow does not arrive.
     *
     * A recording's new figures are written as each minute turns while a trail widget is placed,
     * so a widget being looked at is at most a minute behind. Android's minute does not wake the
     * device: with the screen off it is held back until another alarm wakes it or for up to two
     * minutes (fifteen after five minutes off, an hour after thirty), and when the screen comes on
     * it is sent at once, so the widget is caught up as the hiker wakes the phone. This is only
     * the backstop for a minute that never comes, such as a device whose system holds it back for
     * good: a fix arriving this long after the last write writes again, a quarter of an hour as
     * the iOS app's widget keeps, which costs at most four writes and drawings an hour.
     */
    const val RECORDING_SNAPSHOT_BACKSTOP_MILLIS = 15L * 60L * 1_000L
    const val WALK_SNAPSHOT_THROTTLE_MILLIS = 45L * 1_000L

    /**
     * How long a moving walk's payload is shown as live without a newer one: a walk that is getting
     * somewhere writes far more often than this (see [WALK_SNAPSHOT_THROTTLE_MILLIS]), so one that has
     * gone longer has stopped moving or stopped being followed. See [walkLiveUntilEpochMillis].
     *
     * A walk followed by a running app is written at least every [WALK_HEARTBEAT_MILLIS] even while
     * the hiker stands still (a rest, a lunch stop, a phone with no fix under trees), so going this
     * long without a write means the app is no longer following it: the system ended it, or it
     * crashed. Then the widget keeps where the walk got to and drops what would run on with it.
     */
    const val WALK_LIVE_FOR_MILLIS = 15L * 60L * 1_000L

    /**
     * How often a walk being followed is written again with nothing new to say, well inside
     * [WALK_LIVE_FOR_MILLIS], so a rest on the trail never reads as a walk nobody follows.
     */
    const val WALK_HEARTBEAT_MILLIS = 5L * 60L * 1_000L

    /**
     * Resolves what a placed widget renders at [nowEpochMillis].
     *
     * - If [recording] is present (capturing or paused), it takes over the entire widget, even if
     *   the widget is pinned to a specific hike.
     * - If [pinnedHikeId] is non-null and no recording is active, the widget renders [pinnedTrail]
     *   or its empty state — never falling back to [selectedTrail].
     * - [weather] is attached only when non-expired and matching the drawn subject (hiker for a
     *   recording, or the drawn trail's hike ID for a trail).
     */
    fun resolve(
        nowEpochMillis: Long,
        selectedTrail: SharedTrailSnapshot?,
        pinnedHikeId: HikeId? = null,
        pinnedTrail: SharedTrailSnapshot? = null,
        recording: SharedRecordingSnapshot? = null,
        weather: SharedWeatherReading? = null
    ): TrailWidgetEntry {
        val activeTrail = if (recording != null) {
            null
        } else if (pinnedHikeId != null) {
            pinnedTrail?.takeIf { it.hikeId == pinnedHikeId }
        } else {
            selectedTrail
        }
        val isPinnedMissing = recording == null && pinnedHikeId != null && activeTrail == null
        val matchedWeather = weather
            ?.takeIf { !it.isExpired(nowEpochMillis) }
            ?.takeIf { reading ->
                if (recording != null) {
                    reading.isAboutHiker
                } else {
                    activeTrail != null && reading.isAboutTrail(activeTrail.hikeId)
                }
            }
        return TrailWidgetEntry(
            dateEpochMillis = nowEpochMillis,
            trail = activeTrail,
            recording = recording,
            weather = matchedWeather,
            isPinnedMissing = isPinnedMissing
        )
    }

    /**
     * Selects up to [limit] trail stat chips in priority order: ascent, length, current elevation.
     * Missing values are omitted before cutting to [limit] so a flat/untimed trail promotes later chips,
     * and so is a height that stands for none ([SharedTrailSnapshot.hasPlaceholderHeights]).
     */
    fun trailMetrics(snapshot: SharedTrailSnapshot, limit: Int): List<TrailWidgetMetricCandidate> = selectBand(
        candidates = listOf(
            positiveCandidate(TrailWidgetMetricKind.ASCENT, snapshot.elevationGainMeters),
            positiveCandidate(TrailWidgetMetricKind.LENGTH, snapshot.totalDistanceMeters),
            heightCandidate(snapshot, TrailWidgetMetricKind.CURRENT_ELEVATION, snapshot.liveFix?.elevationMeters)
        ),
        limit = limit
    )

    /**
     * Selects up to [limit] recording stat chips in trail-matched priority order: ascent, hiked
     * distance, average speed so climb and distance never swap positions on takeover.
     */
    fun recordingMetrics(snapshot: SharedRecordingSnapshot, limit: Int): List<TrailWidgetMetricCandidate> = selectBand(
        candidates = listOf(
            positiveCandidate(TrailWidgetMetricKind.ASCENT, snapshot.elevationGainMeters),
            positiveCandidate(TrailWidgetMetricKind.DISTANCE, snapshot.distanceMeters),
            positiveCandidate(TrailWidgetMetricKind.AVERAGE_SPEED, snapshot.averageSpeedMps)
        ),
        limit = limit
    )

    /**
     * Computes when the widget should next refresh: 20 minutes while actively capturing fixes,
     * otherwise a 6-hour safety net, pulled earlier to the first of [changesAtEpochMillis] and a
     * displayed weather reading's expiry still ahead: moments at which what is drawn changes by
     * itself, such as an arrival time passing.
     */
    fun nextRefreshAt(
        afterEpochMillis: Long,
        isCapturingRecording: Boolean = false,
        weatherExpiresAtEpochMillis: Long? = null,
        changesAtEpochMillis: List<Long> = emptyList()
    ): Long {
        val scheduled = afterEpochMillis + if (isCapturingRecording) {
            RECORDING_REFRESH_MILLIS
        } else {
            SAFETY_NET_REFRESH_MILLIS
        }
        return (changesAtEpochMillis + listOfNotNull(weatherExpiresAtEpochMillis))
            .filter { it > afterEpochMillis }
            .fold(scheduled, ::min)
    }

    internal fun positiveCandidate(kind: TrailWidgetMetricKind, value: Double?): TrailWidgetMetricCandidate? =
        if (value != null && value.isFinite() && value > 0.0) {
            TrailWidgetMetricCandidate(kind = kind, rawValue = value)
        } else {
            null
        }

    internal fun finiteCandidate(kind: TrailWidgetMetricKind, value: Double?): TrailWidgetMetricCandidate? =
        if (value != null && value.isFinite()) {
            TrailWidgetMetricCandidate(kind = kind, rawValue = value)
        } else {
            null
        }

    /** One of [snapshot]'s heights, unless they stand for none ([SharedTrailSnapshot.hasPlaceholderHeights]). */
    internal fun heightCandidate(
        snapshot: SharedTrailSnapshot,
        kind: TrailWidgetMetricKind,
        meters: Double?
    ): TrailWidgetMetricCandidate? = if (snapshot.hasPlaceholderHeights) null else finiteCandidate(kind, meters)

    internal fun selectBand(
        candidates: List<TrailWidgetMetricCandidate?>,
        limit: Int
    ): List<TrailWidgetMetricCandidate> {
        if (limit <= 0) return emptyList()
        return candidates.filterNotNull().take(limit)
    }
}
