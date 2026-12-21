package app.openhikes.widget

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.TrailWidgetEntry

/**
 * Generic placeholder trail and recording fixtures used solely for widget gallery previews and
 * screenshot verification — never containing real user library data.
 */
object TrailWidgetPreviewData {
    internal const val PREVIEW_EPOCH_MILLIS = 1_781_510_400_000L

    /** How much of the placeholder loop is a trail whose two ends are apart. */
    private const val OPEN_TRAIL_POINTS = 6

    val placeholderPolyline: List<GeoCoordinate> = listOf(
        GeoCoordinate(47.6300, 12.8600),
        GeoCoordinate(47.6318, 12.8625),
        GeoCoordinate(47.6345, 12.8648),
        GeoCoordinate(47.6370, 12.8632),
        GeoCoordinate(47.6388, 12.8595),
        GeoCoordinate(47.6365, 12.8565),
        GeoCoordinate(47.6330, 12.8572),
        GeoCoordinate(47.6304, 12.8596)
    )

    /**
     * The placeholder loop's heights at even steps: up to a shoulder, a short dip, the top at about
     * three quarters of the way, and down to the start. 945 m stands where the walk is.
     */
    private val placeholderProfileMeters: List<Double> = listOf(
        620, 628, 641, 655, 672, 690, 707, 722, 735, 752, 771, 790, 806, 818, 829, 845,
        862, 880, 896, 908, 915, 918, 916, 912, 910, 914, 921, 929, 937, 945, 956, 970,
        986, 1002, 1018, 1031, 1040, 1034, 1012, 978, 937, 892, 843, 790, 738, 690, 651, 625
    ).map(Int::toDouble)

    val followedTrailSnapshot: SharedTrailSnapshot = SharedTrailSnapshot(
        hikeId = HikeId("preview-pine-ridge-loop"),
        title = "Pine Ridge Loop",
        tintHex = "#2E7D32FF",
        totalDistanceMeters = 8_400.0,
        polyline = placeholderPolyline,
        polylineDistancesMeters = listOf(0.0, 1_500.0, 3_900.0, 5_200.0, 5_200.0, 6_300.0, 7_200.0, 8_400.0),
        pauseIndices = listOf(4),
        elevationLowMeters = 620.0,
        elevationHighMeters = 1_040.0,
        elevationGainMeters = 420.0,
        elevationLossMeters = 415.0,
        elevationProfileMeters = placeholderProfileMeters,
        liveFix = SharedTrailSnapshot.LiveFix(
            coordinate = placeholderPolyline[3],
            distanceAlongRouteMeters = 5_200.0,
            offRouteMeters = 3.0,
            timestampEpochMillis = PREVIEW_EPOCH_MILLIS,
            elevationMeters = 945.0
        ),
        walk = SharedTrailSnapshot.Walk(
            state = SharedTrailSnapshot.Walk.State.ACTIVE,
            coveredFraction = 0.62,
            furthestDistanceMeters = 5_200.0,
            activeSeconds = 3_900.0,
            startedAtEpochMillis = PREVIEW_EPOCH_MILLIS - 3_900_000L,
            secondsLeft = 2_400.0,
            metersLeft = 3_200.0,
            ascentLeftMeters = 95.0,
            direction = TrailWalkDirection.TOWARDS_END
        ),
        updatedAtEpochMillis = PREVIEW_EPOCH_MILLIS
    )

    val activeRecordingSnapshot: SharedRecordingSnapshot = SharedRecordingSnapshot(
        sessionId = "preview-recording",
        startedAtEpochMillis = PREVIEW_EPOCH_MILLIS - 2_100_000L,
        distanceMeters = 3_420.0,
        pointCount = 185,
        polyline = placeholderPolyline.take(5),
        elevationGainMeters = 240.0,
        averageSpeedMps = 1.35,
        elapsedSeconds = 2_040.0,
        isCapturingFixes = true,
        updatedAtEpochMillis = PREVIEW_EPOCH_MILLIS
    )

    val pausedRecordingSnapshot: SharedRecordingSnapshot = activeRecordingSnapshot.copy(
        isCapturingFixes = false
    )

    val trailWeather: SharedWeatherReading = checkNotNull(
        SharedWeatherReading.create(
            temperatureCelsius = 14.0,
            capturedAtEpochMillis = PREVIEW_EPOCH_MILLIS - 600_000L,
            subject = SharedWeatherReading.Subject.Trail(followedTrailSnapshot.hikeId)
        )
    )

    val hikerWeather: SharedWeatherReading = checkNotNull(
        SharedWeatherReading.create(
            temperatureCelsius = 11.0,
            capturedAtEpochMillis = PREVIEW_EPOCH_MILLIS - 300_000L,
            subject = SharedWeatherReading.Subject.Hiker
        )
    )

    fun followedTrailEntry(): TrailWidgetEntry = TrailWidgetEntry(
        dateEpochMillis = PREVIEW_EPOCH_MILLIS,
        trail = followedTrailSnapshot,
        recording = null,
        weather = trailWeather
    )

    fun activeRecordingEntry(): TrailWidgetEntry = TrailWidgetEntry(
        dateEpochMillis = PREVIEW_EPOCH_MILLIS,
        trail = null,
        recording = activeRecordingSnapshot,
        weather = hikerWeather
    )

    fun pausedRecordingEntry(): TrailWidgetEntry = TrailWidgetEntry(
        dateEpochMillis = PREVIEW_EPOCH_MILLIS,
        trail = null,
        recording = pausedRecordingSnapshot,
        weather = hikerWeather
    )

    /** The placeholder loop with nobody on it: its length, climb and heights. */
    fun idleTrailEntry(): TrailWidgetEntry = TrailWidgetEntry(
        dateEpochMillis = PREVIEW_EPOCH_MILLIS,
        trail = followedTrailSnapshot.copy(liveFix = null, walk = null),
        recording = null,
        weather = trailWeather
    )

    /** The placeholder walk, paused partway. */
    fun pausedWalkEntry(): TrailWidgetEntry = TrailWidgetEntry(
        dateEpochMillis = PREVIEW_EPOCH_MILLIS,
        trail = followedTrailSnapshot.copy(
            walk = followedTrailSnapshot.walk?.copy(state = SharedTrailSnapshot.Walk.State.PAUSED)
        ),
        recording = null,
        weather = null
    )

    /** The placeholder trail cut short of its loop, so its two ends are apart, walked back to its start. */
    fun returningWalkEntry(): TrailWidgetEntry = TrailWidgetEntry(
        dateEpochMillis = PREVIEW_EPOCH_MILLIS,
        trail = followedTrailSnapshot.copy(
            title = "Pine Ridge",
            totalDistanceMeters = 6_300.0,
            polyline = placeholderPolyline.take(OPEN_TRAIL_POINTS),
            polylineDistancesMeters = followedTrailSnapshot.polylineDistancesMeters?.take(OPEN_TRAIL_POINTS),
            liveFix = followedTrailSnapshot.liveFix?.copy(
                coordinate = placeholderPolyline[2],
                distanceAlongRouteMeters = 3_900.0
            ),
            walk = followedTrailSnapshot.walk?.copy(
                coveredFraction = 0.38,
                metersLeft = 3_900.0,
                direction = TrailWalkDirection.TOWARDS_START
            )
        ),
        recording = null,
        weather = trailWeather
    )

    fun emptyEntry(): TrailWidgetEntry = TrailWidgetEntry(
        dateEpochMillis = PREVIEW_EPOCH_MILLIS,
        trail = null,
        recording = null,
        weather = null
    )
}
