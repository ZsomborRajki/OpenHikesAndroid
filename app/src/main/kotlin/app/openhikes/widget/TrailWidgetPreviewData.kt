package app.openhikes.widget

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TrailWidgetEntry

/**
 * Generic placeholder trail and recording fixtures used solely for widget gallery previews and
 * screenshot verification — never containing real user library data.
 */
object TrailWidgetPreviewData {
    internal const val PREVIEW_EPOCH_MILLIS = 1_781_510_400_000L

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

    val followedTrailSnapshot: SharedTrailSnapshot = SharedTrailSnapshot(
        hikeId = HikeId("preview-pine-ridge-loop"),
        title = "Pine Ridge Loop",
        tintHex = "#2E7D32FF",
        totalDistanceMeters = 8_400.0,
        polyline = placeholderPolyline,
        pauseIndices = listOf(4),
        elevationLowMeters = 620.0,
        elevationHighMeters = 1_040.0,
        elevationGainMeters = 420.0,
        elevationLossMeters = 415.0,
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
            metersLeft = 3_200.0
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

    fun emptyEntry(): TrailWidgetEntry = TrailWidgetEntry(
        dateEpochMillis = PREVIEW_EPOCH_MILLIS,
        trail = null,
        recording = null,
        weather = null
    )
}
