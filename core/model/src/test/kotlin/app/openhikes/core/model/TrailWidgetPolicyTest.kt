package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailWidgetPolicyTest {
    private val now = 1_750_000_000_000L

    private fun trail(
        id: String = "selected",
        title: String = "Ridge Loop",
        gain: Double? = 480.0,
        distance: Double = 4_200.0,
        liveElevation: Double? = 815.0
    ): SharedTrailSnapshot = SharedTrailSnapshot(
        hikeId = HikeId(id),
        title = title,
        tintHex = "#34C759FF",
        totalDistanceMeters = distance,
        polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
        elevationGainMeters = gain,
        liveFix = liveElevation?.let { elev ->
            SharedTrailSnapshot.LiveFix(
                coordinate = GeoCoordinate(47.635, 12.865),
                distanceAlongRouteMeters = distance / 2.0,
                offRouteMeters = 3.0,
                timestampEpochMillis = now,
                elevationMeters = elev
            )
        },
        updatedAtEpochMillis = now
    )

    private fun recording(
        isCapturingFixes: Boolean = true,
        gain: Double? = 180.0,
        distance: Double = 1_400.0,
        speed: Double? = 1.2
    ): SharedRecordingSnapshot = SharedRecordingSnapshot(
        sessionId = "rec-1",
        startedAtEpochMillis = now - 600_000L,
        distanceMeters = distance,
        pointCount = 120,
        polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.632, 12.862)),
        elevationGainMeters = gain,
        averageSpeedMps = speed,
        isCapturingFixes = isCapturingFixes,
        updatedAtEpochMillis = now
    )

    @Test
    fun recordingTakesOverSelectedAndPinnedTrailsWhetherActiveOrPaused() {
        val selected = trail(id = "selected", title = "Selected")
        val pinned = trail(id = "pinned", title = "Pinned")
        val pausedRec = recording(isCapturingFixes = false)
        val hikerWeather = checkNotNull(
            SharedWeatherReading.create(11.0, now - 60_000L, SharedWeatherReading.Subject.Hiker)
        )

        val entry = TrailWidgetPolicy.resolve(
            nowEpochMillis = now,
            selectedTrail = selected,
            pinnedHikeId = pinned.hikeId,
            pinnedTrail = pinned,
            recording = pausedRec,
            weather = hikerWeather
        )

        assertThat(entry.recording).isEqualTo(pausedRec)
        assertThat(entry.trail).isNull()
        assertThat(entry.weather).isEqualTo(hikerWeather)
        assertThat(entry.deepLink).isEqualTo(TrailWidgetDeepLink.Destination.Recording)
    }

    @Test
    fun pinnedWidgetNeverFallsBackToSelectedTrailWhenPinnedSnapshotIsMissing() {
        val selected = trail(id = "selected")

        val entry = TrailWidgetPolicy.resolve(
            nowEpochMillis = now,
            selectedTrail = selected,
            pinnedHikeId = HikeId("missing-hike"),
            pinnedTrail = null
        )

        assertThat(entry.trail).isNull()
        assertThat(entry.recording).isNull()
        assertThat(entry.isPinnedMissing).isTrue()
        assertThat(entry.deepLink).isNull()
    }

    @Test
    fun weatherMatchesOnlyDrawnSubjectAndDropsWhenExpired() {
        val selected = trail(id = "h1")
        val trailWeather = checkNotNull(
            SharedWeatherReading.create(15.0, now - 600_000L, SharedWeatherReading.Subject.Trail(HikeId("h1")))
        )
        val otherTrailWeather = checkNotNull(
            SharedWeatherReading.create(15.0, now - 600_000L, SharedWeatherReading.Subject.Trail(HikeId("h2")))
        )
        val placeWeather = checkNotNull(
            SharedWeatherReading.create(15.0, now - 600_000L, SharedWeatherReading.Subject.Place)
        )
        val expiredWeather = checkNotNull(
            SharedWeatherReading.create(
                15.0,
                now - SharedWeatherReading.MAXIMUM_AGE_MILLIS - 1_000L,
                SharedWeatherReading.Subject.Trail(HikeId("h1"))
            )
        )

        assertThat(
            TrailWidgetPolicy.resolve(now, selected, weather = trailWeather).weather
        ).isEqualTo(trailWeather)
        assertThat(
            TrailWidgetPolicy.resolve(now, selected, weather = otherTrailWeather).weather
        ).isNull()
        assertThat(
            TrailWidgetPolicy.resolve(now, selected, weather = placeWeather).weather
        ).isNull()
        assertThat(
            TrailWidgetPolicy.resolve(now, selected, weather = expiredWeather).weather
        ).isNull()
    }

    @Test
    fun trailAndRecordingMetricsFollowPriorityOrderAndPromotePastMissingValues() {
        val fullTrail = trail(gain = 480.0, distance = 4_200.0, liveElevation = 0.0)
        assertThat(TrailWidgetPolicy.trailMetrics(fullTrail, limit = 2).map { it.kind }).containsExactly(
            TrailWidgetMetricKind.ASCENT,
            TrailWidgetMetricKind.LENGTH
        ).inOrder()
        assertThat(TrailWidgetPolicy.trailMetrics(fullTrail, limit = 3).map { it.kind }).containsExactly(
            TrailWidgetMetricKind.ASCENT,
            TrailWidgetMetricKind.LENGTH,
            TrailWidgetMetricKind.CURRENT_ELEVATION
        ).inOrder()

        val flatTrail = trail(gain = 0.0, distance = 4_200.0, liveElevation = 0.0)
        assertThat(TrailWidgetPolicy.trailMetrics(flatTrail, limit = 2).map { it.kind }).containsExactly(
            TrailWidgetMetricKind.LENGTH,
            TrailWidgetMetricKind.CURRENT_ELEVATION
        ).inOrder()

        val rec = recording(gain = 180.0, distance = 1_400.0, speed = 1.2)
        assertThat(TrailWidgetPolicy.recordingMetrics(rec, limit = 2).map { it.kind }).containsExactly(
            TrailWidgetMetricKind.ASCENT,
            TrailWidgetMetricKind.DISTANCE
        ).inOrder()
        assertThat(TrailWidgetPolicy.recordingMetrics(rec, limit = 3).map { it.kind }).containsExactly(
            TrailWidgetMetricKind.ASCENT,
            TrailWidgetMetricKind.DISTANCE,
            TrailWidgetMetricKind.AVERAGE_SPEED
        ).inOrder()
    }

    @Test
    fun theElevationChipIsLeftOutWhereTheRoutesHeightsStandForNone() {
        val zeros = trail(gain = 0.0, liveElevation = 0.0).copy(elevationLowMeters = 0.0, elevationHighMeters = 0.0)
        assertThat(TrailWidgetPolicy.trailMetrics(zeros, limit = 3).map { it.kind })
            .containsExactly(TrailWidgetMetricKind.LENGTH)

        // A hiker at the shore of a route that has its own heights is at 0 m, and the chip says so.
        val shore = zeros.copy(elevationLowMeters = -1.4, elevationHighMeters = 2.3)
        assertThat(TrailWidgetPolicy.trailMetrics(shore, limit = 3).map { it.kind })
            .containsExactly(TrailWidgetMetricKind.LENGTH, TrailWidgetMetricKind.CURRENT_ELEVATION)
            .inOrder()
    }

    @Test
    fun nextRefreshPullsEarlierForWeatherExpiryOnlyAndUsesRecordingCadenceOnlyWhileCapturing() {
        val safetyNet = TrailWidgetPolicy.nextRefreshAt(now, isCapturingRecording = false)
        assertThat(safetyNet).isEqualTo(now + TrailWidgetPolicy.SAFETY_NET_REFRESH_MILLIS)

        val soonExpiry = now + 40L * 60L * 1_000L
        assertThat(TrailWidgetPolicy.nextRefreshAt(now, false, soonExpiry)).isEqualTo(soonExpiry)

        val farExpiry = now + 24L * 60L * 60L * 1_000L
        assertThat(TrailWidgetPolicy.nextRefreshAt(now, false, farExpiry)).isEqualTo(safetyNet)

        val pastExpiry = now - 60_000L
        assertThat(TrailWidgetPolicy.nextRefreshAt(now, false, pastExpiry)).isEqualTo(safetyNet)

        val capturing = TrailWidgetPolicy.nextRefreshAt(
            now,
            isCapturingRecording = true,
            weatherExpiresAtEpochMillis = soonExpiry
        )
        assertThat(capturing).isEqualTo(now + TrailWidgetPolicy.RECORDING_REFRESH_MILLIS)
    }

    @Test
    fun aWalkUnderWayIsRedrawnWhenItsArrivalPassesAndAgainWhenItStopsReadingAsLive() {
        val walking = trail().copy(
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.ACTIVE,
                coveredFraction = 0.5,
                furthestDistanceMeters = 2_100.0,
                activeSeconds = 1_200.0,
                startedAtEpochMillis = now - 1_200_000L,
                secondsLeft = 600.0
            )
        )
        val arrival = now + 600_000L
        val goesQuiet = now + TrailWidgetPolicy.WALK_LIVE_FOR_MILLIS

        assertThat(walking.arrivalEpochMillis).isEqualTo(arrival)
        assertThat(walking.walkLiveUntilEpochMillis).isEqualTo(goesQuiet)
        assertThat(TrailWidgetEntry(now, walking, null, null).nextRefreshAtEpochMillis()).isEqualTo(arrival)
        // Drawn again at the arrival, it next changes as it stops reading as live.
        assertThat(TrailWidgetEntry(arrival, walking, null, null).nextRefreshAtEpochMillis()).isEqualTo(goesQuiet)
        assertThat(TrailWidgetEntry(goesQuiet, walking, null, null).nextRefreshAtEpochMillis())
            .isEqualTo(goesQuiet + TrailWidgetPolicy.SAFETY_NET_REFRESH_MILLIS)
        assertThat(walking.isWalkLiveAt(goesQuiet - 1L)).isTrue()
        assertThat(walking.isWalkLiveAt(goesQuiet)).isFalse()

        // A paused or finished walk, and a trail nobody is on, has nothing that runs on.
        val paused = walking.copy(walk = walking.walk?.copy(state = SharedTrailSnapshot.Walk.State.PAUSED))
        assertThat(paused.walkLiveUntilEpochMillis).isNull()
        assertThat(paused.isWalkLiveAt(now + 24L * 60L * 60L * 1_000L)).isTrue()
        assertThat(trail().walkLiveUntilEpochMillis).isNull()
        assertThat(TrailWidgetEntry(now, paused, null, null).nextRefreshAtEpochMillis())
            .isEqualTo(now + TrailWidgetPolicy.SAFETY_NET_REFRESH_MILLIS)
    }

    @Test
    fun deepLinkRoundTripsReadOnlyNavigationAndRejectsCommandOrUnknownUrls() {
        val hikeId = HikeId("hike-42")
        assertThat(TrailWidgetDeepLink.parse(TrailWidgetDeepLink.hikeUri(hikeId)))
            .isEqualTo(TrailWidgetDeepLink.Destination.Hike(hikeId))
        assertThat(TrailWidgetDeepLink.parse(TrailWidgetDeepLink.recordingUri()))
            .isEqualTo(TrailWidgetDeepLink.Destination.Recording)
        assertThat(TrailWidgetDeepLink.askToStartRecordingUri()).isEqualTo("openhikes://recording/ask-start")
        assertThat(TrailWidgetDeepLink.askToStopRecordingUri()).isEqualTo("openhikes://recording/ask-stop")
        val destinations = listOf(
            TrailWidgetDeepLink.Destination.Hike(hikeId),
            TrailWidgetDeepLink.Destination.Recording,
            TrailWidgetDeepLink.Destination.AskToStartRecording,
            TrailWidgetDeepLink.Destination.AskToStopRecording
        )
        for (destination in destinations) {
            assertThat(TrailWidgetDeepLink.parse(TrailWidgetDeepLink.uriFor(destination))).isEqualTo(destination)
        }
        assertThat(TrailWidgetDeepLink.parse("openhikes://recording/start")).isNull()
        assertThat(TrailWidgetDeepLink.parse("openhikes://recording/stop")).isNull()
        assertThat(TrailWidgetDeepLink.parse("https://openhikes.app/hike/42")).isNull()
        assertThat(TrailWidgetDeepLink.parse("openhikes://recording/unknown")).isNull()
        assertThat(TrailWidgetDeepLink.parse("openhikes://hike/")).isNull()
    }
}
