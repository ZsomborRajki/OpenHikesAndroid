package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.TrailWidgetPolicy
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailWidgetFormatterTest {
    private val words = ResourceFormatterWords(RuntimeEnvironment.getApplication())

    private val now = 1_750_000_000_000L

    @Test
    fun idleTrailSpeechOmitsProgressStatusSoLengthIsNotSpokenTwice() {
        val snapshot = SharedTrailSnapshot(
            hikeId = HikeId("h1"),
            title = "Thumsee Loop",
            tintHex = "#34C759FF",
            totalDistanceMeters = 4_200.0,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            elevationGainMeters = 480.0,
            updatedAtEpochMillis = now
        )
        val metrics = TrailWidgetFormatter.formatMetrics(
            candidates = TrailWidgetPolicy.trailMetrics(snapshot, limit = 2),
            unit = DistanceUnit.METRIC,
            words = words,
            locale = Locale.US
        )
        val weather = checkNotNull(
            SharedWeatherReading.create(12.2, now, SharedWeatherReading.Subject.Trail(snapshot.hikeId))
        )

        assertThat(TrailWidgetFormatter.progressStatusText(snapshot, DistanceUnit.METRIC, words, Locale.US)).isNull()

        val spoken = TrailWidgetFormatter.trailAccessibilityDescription(
            snapshot = snapshot,
            metrics = metrics,
            weather = weather,
            units = RegionalUnits(),
            words = words,
            locale = Locale.US
        )
        assertThat(spoken).isEqualTo("Thumsee Loop, Ascent 480 meters, Length 4.2 kilometers, 12 degrees Celsius")
    }

    @Test
    fun pausedWalkUsesCoverageAndDirectedRemainingDistanceInSpeech() {
        val snapshot = SharedTrailSnapshot(
            hikeId = HikeId("h1"),
            title = "Thumsee Loop",
            tintHex = "#34C759FF",
            totalDistanceMeters = 10_000.0,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            elevationGainMeters = 420.0,
            polylineDistancesMeters = listOf(0.0, 10_000.0),
            liveFix = SharedTrailSnapshot.LiveFix(
                coordinate = GeoCoordinate(47.635, 12.865),
                distanceAlongRouteMeters = 6_200.0,
                offRouteMeters = 4.0,
                timestampEpochMillis = now,
                elevationMeters = 750.0
            ),
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.PAUSED,
                coveredFraction = 0.5,
                furthestDistanceMeters = 8_000.0,
                activeSeconds = 1_800.0,
                startedAtEpochMillis = now - 1_800_000L,
                metersLeft = 6_200.0,
                direction = TrailWalkDirection.TOWARDS_START
            ),
            updatedAtEpochMillis = now
        )

        val status = TrailWidgetFormatter.progressStatusText(snapshot, DistanceUnit.METRIC, words, Locale.US)
        assertThat(status).isEqualTo("Paused · 50% hiked · 6.2 km left")
        val spoken = TrailWidgetFormatter.trailAccessibilityDescription(
            snapshot,
            emptyList(),
            null,
            RegionalUnits(),
            words,
            Locale.US
        )
        val stats = TrailWidgetFormatter.trailStats(snapshot, now, DistanceUnit.METRIC, words, Locale.US)
        assertThat(spoken).contains("Toward the trail start")
        assertThat(stats.spokenLead).contains("Toward the trail start")

        val oldSnapshot = snapshot.copy(walk = checkNotNull(snapshot.walk).copy(direction = null))
        val oldStats = TrailWidgetFormatter.trailStats(oldSnapshot, now, DistanceUnit.METRIC, words, Locale.US)
        assertThat(oldStats.spokenLead).doesNotContain("Toward the trail start")
        assertThat(oldStats.progress).isEqualTo(stats.progress)
    }

    @Test
    fun recordingSpeechIncludesPausedTitlePointCountMetricsAndImperialWeatherWithoutDuplicatingDistance() {
        val snapshot = SharedRecordingSnapshot(
            sessionId = "rec-1",
            startedAtEpochMillis = now - 900_000L,
            distanceMeters = 1_609.344,
            pointCount = 120,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            elevationGainMeters = 100.0,
            averageSpeedMps = 1.34112,
            isCapturingFixes = false,
            updatedAtEpochMillis = now
        )
        val metrics = TrailWidgetFormatter.formatMetrics(
            candidates = TrailWidgetPolicy.recordingMetrics(snapshot, limit = 3),
            unit = DistanceUnit.IMPERIAL,
            words = words,
            locale = Locale.US
        )
        val weather = checkNotNull(
            SharedWeatherReading.create(10.0, now, SharedWeatherReading.Subject.Hiker)
        )

        val spoken = TrailWidgetFormatter.recordingAccessibilityDescription(
            snapshot = snapshot,
            metrics = metrics,
            weather = weather,
            units = RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.FAHRENHEIT),
            words = words,
            locale = Locale.US
        )
        assertThat(spoken).isEqualTo(
            "Recording Paused, 120 pts, Ascent 328 feet, Hiked 1.0 miles, " +
                "Average speed 3.0 miles per hour, 50 degrees Fahrenheit"
        )
    }

    @Test
    @Config(qualifiers = "ru")
    fun widgetPhrasesAreWholeSentencesInTheAppLanguageWithItsPlurals() {
        val russian = Locale.forLanguageTag("ru")
        val russianWords = ResourceFormatterWords(RuntimeEnvironment.getApplication())
        val snapshot = SharedTrailSnapshot(
            hikeId = HikeId("h1"),
            title = "Thumsee Loop",
            tintHex = "#34C759FF",
            totalDistanceMeters = 10_000.0,
            polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
            liveFix = SharedTrailSnapshot.LiveFix(
                coordinate = GeoCoordinate(47.635, 12.865),
                distanceAlongRouteMeters = 6_200.0,
                offRouteMeters = 4.0,
                timestampEpochMillis = now
            ),
            walk = SharedTrailSnapshot.Walk(
                state = SharedTrailSnapshot.Walk.State.PAUSED,
                coveredFraction = 0.5,
                furthestDistanceMeters = 8_000.0,
                activeSeconds = 1_800.0,
                startedAtEpochMillis = now - 1_800_000L,
                metersLeft = 6_200.0
            ),
            updatedAtEpochMillis = now
        )

        assertThat(TrailWidgetFormatter.progressStatusText(snapshot, DistanceUnit.METRIC, russianWords, russian))
            .isEqualTo("На паузе · Пройдено 50\u00A0% · осталось 6,2 км")
        assertThat(TrailWidgetFormatter.pointCountText(1, russianWords, russian)).isEqualTo("1 точка")
        assertThat(TrailWidgetFormatter.pointCountText(3, russianWords, russian)).isEqualTo("3 точки")
        assertThat(TrailWidgetFormatter.pointCountText(120, russianWords, russian)).isEqualTo("120 точек")
    }

    private val utc = ZoneOffset.UTC

    /** The placeholder loop: 8.4 km, a walk 62 % along it with 40 minutes and 3.2 km to go. */
    private val walkingTrail = SharedTrailSnapshot(
        hikeId = HikeId("pine-ridge"),
        title = "Pine Ridge Loop",
        tintHex = "#2E7D32FF",
        totalDistanceMeters = 8_400.0,
        polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
        elevationLowMeters = 620.0,
        elevationHighMeters = 1_040.0,
        elevationGainMeters = 420.0,
        elevationLossMeters = 415.0,
        elevationProfileMeters = listOf(620.0, 945.0, 1_040.0, 625.0),
        liveFix = SharedTrailSnapshot.LiveFix(
            coordinate = GeoCoordinate(47.635, 12.865),
            distanceAlongRouteMeters = 5_200.0,
            offRouteMeters = 3.0,
            timestampEpochMillis = now,
            elevationMeters = 945.0
        ),
        walk = SharedTrailSnapshot.Walk(
            state = SharedTrailSnapshot.Walk.State.ACTIVE,
            coveredFraction = 0.62,
            furthestDistanceMeters = 5_200.0,
            activeSeconds = 3_900.0,
            startedAtEpochMillis = now - 3_900_000L,
            secondsLeft = 2_400.0,
            metersLeft = 3_200.0,
            ascentLeftMeters = 95.0
        ),
        updatedAtEpochMillis = now
    )

    private val recording = SharedRecordingSnapshot(
        sessionId = "session",
        startedAtEpochMillis = now - 2_100_000L,
        distanceMeters = 3_420.0,
        pointCount = 185,
        polyline = listOf(GeoCoordinate(47.63, 12.86)),
        elevationGainMeters = 240.0,
        averageSpeedMps = 1.35,
        elapsedSeconds = 2_040.0,
        updatedAtEpochMillis = now
    )

    private fun String.plainSpaces(): String = replace('\u202F', ' ').replace('\u00A0', ' ')

    @Test
    fun aWalkUnderWayLeadsWithTheTimeLeftOverTheDistanceLeftAndWhenItArrives() {
        val stats = TrailWidgetFormatter.trailStats(walkingTrail, now, DistanceUnit.METRIC, words, Locale.US, utc)

        assertThat(stats.title).isEqualTo("Pine Ridge Loop")
        assertThat(stats.stateGlyph).isNull()
        assertThat(stats.heading).isEqualTo("40m left")
        // Written at 15:06:40 UTC with 40 minutes to go.
        assertThat(stats.detail?.plainSpaces()).isEqualTo("3.2 km · arrive about 3:46 PM")
        assertThat(stats.chips).isEmpty()
        assertThat(stats.progress?.fraction).isWithin(1e-9).of(0.62)
        assertThat(stats.progress?.percent).isEqualTo("62%")
        assertThat(stats.lines.map { it.text }).containsExactly(
            "95 m still to climb",
            "945 m now · top 1,040 m"
        ).inOrder()
        assertThat(stats.grid.map { "${it.spokenLabel} ${it.value}" }).containsExactly(
            "Climb left 95 m",
            "Elevation 945 m",
            "Highest point 1,040 m",
            "Elapsed 1h 5m",
            "Hiked 5.2 km",
            "Length 8.4 km"
        ).inOrder()
        assertThat(stats.profile?.position).isWithin(1e-9).of(5_200.0 / 8_400.0)
        assertThat(stats.isGridProminent).isFalse()
    }

    @Test
    fun theWalksWidgetIsOneSpokenElementInWordsWithTheFiguresItsSizeDraws() {
        val stats = TrailWidgetFormatter.trailStats(walkingTrail, now, DistanceUnit.METRIC, words, Locale.US, utc)
        val weather = checkNotNull(
            SharedWeatherReading.create(14.0, now, SharedWeatherReading.Subject.Trail(walkingTrail.hikeId))
        )
        val weatherSpoken = TrailWidgetFormatter.temperatureSpoken(weather, TemperatureUnit.CELSIUS, Locale.US)

        assertThat(stats.accessibilityDescription(TrailStatsPresentation.Detail.LINES, weatherSpoken).plainSpaces())
            .isEqualTo(
                "Pine Ridge Loop, 40 minutes left, 3.2 kilometers, arrive about 3:46 PM, 62 percent hiked, " +
                    "95 meters still to climb, 945 meters now · top 1,040 meters, 14 degrees Celsius"
            )
        assertThat(stats.accessibilityDescription(TrailStatsPresentation.Detail.GRID, weatherSpoken = null))
            .contains("Highest point 1,040 meters, Elapsed 1 hour 5 minutes, Hiked 5.2 kilometers")
    }

    @Test
    @Config(qualifiers = "ja-rJP")
    fun japaneseWidgetLabelsTheDistanceHikedAndSpeaksItsUnitInJapanese() {
        val stats = TrailWidgetFormatter.trailStats(walkingTrail, now, DistanceUnit.METRIC, words, Locale.JAPAN, utc)

        assertThat(stats.grid.map { "${it.spokenLabel} ${it.value}" }).contains("歩行距離 5.2 km")
        assertThat(stats.accessibilityDescription(TrailStatsPresentation.Detail.GRID, weatherSpoken = null))
            .contains("歩行距離 5.2 キロメートル")
    }

    @Test
    fun aTrailNobodyIsOnLeadsWithItsLengthClimbAndHeights() {
        val idle = walkingTrail.copy(liveFix = null, walk = null)

        val stats = TrailWidgetFormatter.trailStats(idle, now, DistanceUnit.METRIC, words, Locale.US, utc)

        assertThat(stats.heading).isEqualTo("8.4 km")
        assertThat(stats.detail).isNull()
        assertThat(stats.chips.map { it.value }).containsExactly("420 m", "415 m").inOrder()
        assertThat(stats.progress).isNull()
        assertThat(stats.lines.map { it.text }).containsExactly("Lowest 620 m · top 1,040 m")
        assertThat(stats.grid.map { it.value }).containsExactly("1,040 m", "620 m").inOrder()
        assertThat(stats.profile?.position).isNull()
        assertThat(stats.accessibilityDescription(TrailStatsPresentation.Detail.LINES, weatherSpoken = null))
            .isEqualTo(
                "Pine Ridge Loop, 8.4 kilometers long, Ascent 420 meters, Descent 415 meters, " +
                    "Lowest 620 meters · top 1,040 meters"
            )
    }

    @Test
    fun aPausedWalkSaysSoAndNamesNoArrival() {
        val paused = walkingTrail.copy(
            walk = walkingTrail.walk?.copy(state = SharedTrailSnapshot.Walk.State.PAUSED)
        )

        val stats = TrailWidgetFormatter.trailStats(paused, now, DistanceUnit.METRIC, words, Locale.US, utc)

        assertThat(stats.stateGlyph).isEqualTo(TrailStatsPresentation.StateGlyph.PAUSED)
        assertThat(stats.heading).isEqualTo("40m left")
        assertThat(stats.detail).isEqualTo("3.2 km")
        assertThat(stats.spokenLead.first()).isEqualTo("Paused")
    }

    @Test
    fun timeLeftAndArrivalExpireTogetherUntilAFreshEstimateArrives() {
        val trail = walkingTrail.copy(walk = walkingTrail.walk?.copy(secondsLeft = 120.0))
        val deadline = now + 120_000L
        fun stats(at: Long, snapshot: SharedTrailSnapshot = trail) =
            TrailWidgetFormatter.trailStats(snapshot, at, DistanceUnit.METRIC, words, Locale.US, utc)

        assertThat(stats(deadline - 1L).heading).isEqualTo("2m left")
        assertThat(stats(deadline - 1L).detail).contains("arrive about")
        for (at in listOf(deadline, deadline + 1L)) {
            val expired = stats(at)
            assertThat(expired.heading).isEqualTo("3.2 km left")
            assertThat(expired.detail).isEqualTo("8.4 km long")
            assertThat(expired.spokenLead)
                .containsExactly("3.2 kilometers left", "8.4 kilometers long", "62 percent hiked")
        }
        val fresh = stats(deadline, trail.copy(updatedAtEpochMillis = deadline))
        assertThat(fresh.heading).isEqualTo("2m left")
        assertThat(fresh.detail).contains("arrive about")
    }

    @Test
    fun aFinishedWalkAndAWalkWithNoEstimateLeadWithWhatTheyCanSay() {
        val walk = checkNotNull(walkingTrail.walk)
        val finished = walkingTrail.copy(walk = walk.copy(state = SharedTrailSnapshot.Walk.State.FINISHED))
        val noEstimate = walkingTrail.copy(walk = walk.copy(secondsLeft = null))

        assertThat(TrailWidgetFormatter.trailStats(finished, now, DistanceUnit.METRIC, words, Locale.US, utc).heading)
            .isEqualTo("Finished")
        val untimed = TrailWidgetFormatter.trailStats(noEstimate, now, DistanceUnit.METRIC, words, Locale.US, utc)
        assertThat(untimed.heading).isEqualTo("3.2 km left")
        assertThat(untimed.detail).isEqualTo("8.4 km long")
    }

    @Test
    fun noClimbAheadDrawsNoClimbLineAndAnUnmeasuredOneFallsBackToTheRoutesClimb() {
        val walk = checkNotNull(walkingTrail.walk)
        val downhill = walkingTrail.copy(walk = walk.copy(ascentLeftMeters = 0.0))
        val unmeasured = walkingTrail.copy(walk = walk.copy(ascentLeftMeters = null))

        assertThat(
            TrailWidgetFormatter.trailStats(downhill, now, DistanceUnit.METRIC, words, Locale.US, utc).lines.map {
                it.text
            }
        ).containsExactly("945 m now · top 1,040 m")
        assertThat(
            TrailWidgetFormatter.trailStats(
                unmeasured,
                now,
                DistanceUnit.METRIC,
                words,
                Locale.US,
                utc
            ).lines.first().text
        ).isEqualTo("Ascent 420 m")
    }

    @Test
    fun aRecordingLeadsWithItsClockInWholeMinutesAndWhenTheClockStarted() {
        val stats = TrailWidgetFormatter.recordingStats(
            snapshot = recording,
            nowEpochMillis = now + 300_000L,
            unit = DistanceUnit.METRIC,
            words = words,
            locale = Locale.US,
            zoneId = utc
        )

        assertThat(stats.title).isEqualTo("Recording Hike")
        assertThat(stats.stateGlyph).isEqualTo(TrailStatsPresentation.StateGlyph.RECORDING)
        // 34 minutes when written, five more since.
        assertThat(stats.heading).isEqualTo("39m")
        assertThat(stats.detail?.plainSpaces()).isEqualTo("Started 2:32 PM")
        assertThat(stats.progress).isNull()
        assertThat(stats.profile).isNull()
        assertThat(stats.lines.map { it.text }).containsExactly("3.4 km · 4.9 km/h", "240 m climbed").inOrder()
        assertThat(stats.grid.map { it.value }).containsExactly("3.4 km", "4.9 km/h", "240 m", "185").inOrder()
        assertThat(stats.isGridProminent).isTrue()
        assertThat(stats.spokenLead.first()).isEqualTo("Elapsed 39 minutes")
    }

    @Test
    fun aMovingWalkThatHasGoneQuietKeepsWhereItGotToButNotWhatRunsOnWithTheClock() {
        // Nothing written for as long as a walk under way never goes quiet: its process is gone.
        val later = now + TrailWidgetPolicy.WALK_LIVE_FOR_MILLIS

        val stats = TrailWidgetFormatter.trailStats(walkingTrail, later, DistanceUnit.METRIC, words, Locale.US, utc)

        assertThat(stats.heading).isEqualTo("3.2 km left")
        // No arrival: the detail falls back to the route's length, as for a walk with no estimate.
        assertThat(stats.detail).isEqualTo("8.4 km long")
        assertThat(stats.progress?.percent).isEqualTo("62%")
        assertThat(stats.grid.map { it.spokenLabel }).doesNotContain("Elapsed")
        assertThat(stats.grid.map { it.spokenLabel }).contains("Hiked")
        // A minute short of that, it is still under way.
        val justBefore = TrailWidgetFormatter.trailStats(
            walkingTrail,
            later - 60_000L,
            DistanceUnit.METRIC,
            words,
            Locale.US,
            utc
        )
        assertThat(justBefore.heading).isEqualTo("40m left")
    }

    @Test
    fun aPausedRecordingSaysSoOnceInPlaceOfAClockThatWouldStandStill() {
        val stats = TrailWidgetFormatter.recordingStats(
            snapshot = recording.copy(isCapturingFixes = false),
            nowEpochMillis = now,
            unit = DistanceUnit.METRIC,
            words = words,
            locale = Locale.US,
            zoneId = utc
        )

        // The heading says it, the line a glance reads first; the title only names what is paused.
        assertThat(stats.title).isEqualTo("Hike Recording")
        assertThat(stats.stateGlyph).isEqualTo(TrailStatsPresentation.StateGlyph.PAUSED)
        // The widget is not redrawn as the minutes of a pause turn, so no clock is shown to stop.
        assertThat(stats.heading).isEqualTo("Paused")
        assertThat(stats.detail?.plainSpaces()).isEqualTo("Started 2:32 PM")
        assertThat(stats.spokenLead.first()).isEqualTo("Paused")
        // TalkBack reads the title, then the heading: the word once, at either size.
        for (detail in TrailStatsPresentation.Detail.entries) {
            val spoken = stats.accessibilityDescription(detail, weatherSpoken = "11 degrees Celsius").plainSpaces()
            assertThat(spoken).startsWith("Hike Recording, Paused, Started 2:32 PM, ")
            assertThat(Regex("paused", RegexOption.IGNORE_CASE).findAll(spoken).count()).isEqualTo(1)
        }
        // A recording that runs keeps the title the Trail widget gives it, with its clock under it.
        assertThat(
            TrailWidgetFormatter.recordingStats(recording, now, DistanceUnit.METRIC, words, Locale.US, utc).title
        ).isEqualTo("Recording Hike")
    }

    @Test
    @Config(qualifiers = "de")
    fun aPausedRecordingSaysSoOnceInEveryLanguageItsTitleNamesTheRecording() {
        val german = ResourceFormatterWords(RuntimeEnvironment.getApplication())
        val stats = TrailWidgetFormatter.recordingStats(
            snapshot = recording.copy(isCapturingFixes = false),
            nowEpochMillis = now,
            unit = DistanceUnit.METRIC,
            words = german,
            locale = Locale.GERMANY,
            zoneId = utc
        )

        assertThat(stats.title).isEqualTo("Wanderaufzeichnung")
        assertThat(stats.heading).isEqualTo("Pausiert")
        assertThat(stats.accessibilityDescription(TrailStatsPresentation.Detail.LINES, weatherSpoken = null))
            .startsWith("Wanderaufzeichnung, Pausiert, ")
    }

    @Test
    fun trailWidgetsShowSeaLevelAndOmitMissingHeights() {
        fun stats(snapshot: SharedTrailSnapshot) =
            TrailWidgetFormatter.trailStats(snapshot, now, DistanceUnit.METRIC, words, Locale.US, utc)
        fun trailChips(snapshot: SharedTrailSnapshot) = TrailWidgetFormatter.formatMetrics(
            TrailWidgetPolicy.trailMetrics(snapshot, limit = 3),
            DistanceUnit.METRIC,
            words,
            Locale.US
        )

        val sea = walkingTrail.copy(
            elevationLowMeters = 0.0,
            elevationHighMeters = 0.0,
            elevationGainMeters = 0.0,
            elevationLossMeters = 0.0,
            elevationProfileMeters = List(4) { 0.0 },
            liveFix = walkingTrail.liveFix?.copy(elevationMeters = 0.0),
            walk = walkingTrail.walk?.copy(ascentLeftMeters = 0.0)
        )
        val idle = sea.copy(liveFix = null, walk = null)
        val idleStats = stats(idle)
        assertThat(idleStats.lines.map { it.text }).containsExactly("Lowest 0 m · top 0 m")
        assertThat(idleStats.chips).isEmpty()
        assertThat(idleStats.grid.map { "${it.spokenLabel} ${it.value}" })
            .containsExactly("Highest point 0 m", "Lowest point 0 m")
        assertThat(idleStats.profile?.levels).isEqualTo(List(4) { 0.0 })
        assertThat(idleStats.accessibilityDescription(TrailStatsPresentation.Detail.LINES, weatherSpoken = null))
            .isEqualTo("Pine Ridge Loop, 8.4 kilometers long, Lowest 0 meters · top 0 meters")

        val walkingStats = stats(sea)
        assertThat(walkingStats.lines.map { it.text }).containsExactly("0 m now · top 0 m")
        assertThat(walkingStats.grid.map { "${it.spokenLabel} ${it.value}" })
            .containsAtLeast("Elevation 0 m", "Highest point 0 m")
        assertThat(trailChips(sea).map { it.value }).containsExactly("8.4 km", "0 m").inOrder()
        assertThat(trailChips(sea).map { it.accessibilityPhrase }).contains("Elevation 0 meters")

        val missing = sea.copy(
            elevationLowMeters = null,
            elevationHighMeters = null,
            elevationGainMeters = null,
            elevationLossMeters = null,
            elevationProfileMeters = null,
            liveFix = sea.liveFix?.copy(elevationMeters = null),
            walk = sea.walk?.copy(ascentLeftMeters = null)
        )
        val idleMissing = stats(missing.copy(liveFix = null, walk = null))
        assertThat(idleMissing.lines).isEmpty()
        assertThat(idleMissing.chips).isEmpty()
        assertThat(idleMissing.grid).isEmpty()
        assertThat(idleMissing.profile).isNull()
        assertThat(idleMissing.accessibilityDescription(TrailStatsPresentation.Detail.LINES, weatherSpoken = null))
            .isEqualTo("Pine Ridge Loop, 8.4 kilometers long")

        val walkingMissing = stats(missing)
        assertThat(walkingMissing.lines).isEmpty()
        assertThat(walkingMissing.grid.map { it.spokenLabel })
            .containsNoneOf("Elevation", "Highest point", "Lowest point")
        assertThat(walkingMissing.profile).isNull()
        assertThat(trailChips(missing).map { it.accessibilityPhrase }).containsExactly("Length 8.4 kilometers")

        val coast = idle.copy(elevationHighMeters = 2.3)
        assertThat(stats(coast).lines.map { it.text }).containsExactly("Lowest 0 m · top 2 m")
        // A polder's path rounds to sea level, which has no minus sign.
        val polder = idle.copy(elevationLowMeters = -0.4, elevationHighMeters = -0.1)
        assertThat(stats(polder).lines.map { it.text }).containsExactly("Lowest 0 m · top 0 m")
        assertThat(stats(polder).grid.map { it.value }).containsExactly("0 m", "0 m")
    }

    @Test
    @Config(qualifiers = "ru")
    fun theStatsAreWholeSentencesInTheAppLanguage() {
        val russian = Locale.forLanguageTag("ru")
        val russianWords = ResourceFormatterWords(RuntimeEnvironment.getApplication())

        val stats = TrailWidgetFormatter.trailStats(walkingTrail, now, DistanceUnit.METRIC, russianWords, russian, utc)

        assertThat(stats.heading.plainSpaces()).isEqualTo("Осталось 40 мин")
        assertThat(stats.lines.first().text.plainSpaces()).isEqualTo("Осталось 95 м подъема")
        assertThat(stats.spokenLead.last().plainSpaces()).isEqualTo("Пройдено 62 %")
    }
}
