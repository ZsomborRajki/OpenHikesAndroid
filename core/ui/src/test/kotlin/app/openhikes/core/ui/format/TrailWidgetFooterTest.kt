package app.openhikes.core.ui.format

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.SharedTrailSnapshot
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.model.TrailWidgetPolicy
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * What the Trail widget's bottom line says, and when it says nothing. It is there only while
 * something is happening: the widget is a map, and one nobody is on keeps its lower edge.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TrailWidgetFooterTest {
    private val words = ResourceFormatterWords(RuntimeEnvironment.getApplication())

    @Test
    fun aTrailNobodyIsOnHasNoBottomLine() {
        assertThat(footer(trail())).isNull()
    }

    @Test
    fun aWalkSaysItsTimeLeftAndWhenItArrivesInBothLengths() {
        val footer = checkNotNull(footer(trail(hasFix = true, walk = walk())))

        assertThat(footer.lead).isEqualTo(TrailWidgetFooter.Lead.Words("1h 30m left"))
        assertThat(footer.isPaused).isFalse()
        assertThat(footer.arrival).isEqualTo(TrailWidgetFooter.Arrival(words = "arrive about 16:36", time = "16:36"))
        assertThat(footer.metric).isNull()
        assertThat(footer.spoken).containsExactly("1 hour 30 minutes left", "arrive about 16:36").inOrder()
    }

    @Test
    fun aWalkUnderWayKeepsItsTimeLeftUntilItsArrivalAndThenSaysTheDistance() {
        val snapshot = trail(hasFix = true, walk = walk(secondsLeft = 600.0))
        val arrival = NOW + 600_000L

        val before = checkNotNull(footer(snapshot, arrival - 1_000L))
        assertThat(before.lead).isEqualTo(TrailWidgetFooter.Lead.Words("10m left"))
        assertThat(before.arrival).isNotNull()

        for (late in listOf(0L, 1_000L)) {
            val after = checkNotNull(footer(snapshot, arrival + late))
            assertWithMessage("$late ms past the arrival").that(after.lead)
                .isEqualTo(TrailWidgetFooter.Lead.Words("6.0 km left"))
            assertThat(after.arrival).isNull()
            // The distance left is in the status already.
            assertThat(after.spoken).isEmpty()
        }
    }

    @Test
    fun aWalkNoLongerLiveSaysTheDistanceLeftBeforeItsArrival() {
        val snapshot = trail(hasFix = true, walk = walk())

        val footer = checkNotNull(footer(snapshot, NOW + TrailWidgetPolicy.WALK_LIVE_FOR_MILLIS))

        assertThat(footer.lead).isEqualTo(TrailWidgetFooter.Lead.Words("6.0 km left"))
        assertThat(footer.arrival).isNull()
    }

    @Test
    fun aWalkWithNoEstimateSaysTheDistanceLeftAndSpeaksNothingTwice() {
        val footer = checkNotNull(footer(trail(hasFix = true, walk = walk(secondsLeft = null))))

        assertThat(footer.lead).isEqualTo(TrailWidgetFooter.Lead.Words("6.0 km left"))
        assertThat(footer.arrival).isNull()
        assertThat(footer.spoken).isEmpty()
    }

    @Test
    fun aFollowWithNoWalkSaysTheDistanceToTheRoutesEnd() {
        val footer = checkNotNull(footer(trail(hasFix = true)))

        assertThat(footer.lead).isEqualTo(TrailWidgetFooter.Lead.Words("7.5 km left"))
        assertThat(footer.arrival).isNull()
        assertThat(footer.isPaused).isFalse()
    }

    @Test
    fun aPausedWalkIsMarkedNamesNoArrivalAndKeepsItsEstimateHoweverLateItIsDrawn() {
        val snapshot = trail(hasFix = true, walk = walk(SharedTrailSnapshot.Walk.State.PAUSED))
        for (secondsOn in listOf(0L, 86_400L)) {
            val footer = checkNotNull(footer(snapshot, NOW + secondsOn * 1_000L))
            assertThat(footer.isPaused).isTrue()
            assertThat(footer.lead).isEqualTo(TrailWidgetFooter.Lead.Words("1h 30m left"))
            assertThat(footer.arrival).isNull()
        }
    }

    @Test
    fun aFinishedWalkSaysSoAndNothingAboutWhatIsLeft() {
        val footer = checkNotNull(footer(trail(hasFix = true, walk = walk(SharedTrailSnapshot.Walk.State.FINISHED))))

        assertThat(footer.lead).isEqualTo(TrailWidgetFooter.Lead.Words("Finished"))
        assertThat(footer.arrival).isNull()
        assertThat(footer.spoken).containsExactly("Finished")
    }

    @Test
    fun aWalkWithNeitherAPositionNorAnEstimateHasNoBottomLine() {
        assertThat(footer(trail(walk = walk(secondsLeft = null, metersLeft = null)))).isNull()
    }

    @Test
    fun aRecordingLeadsWithItsClockAndSpeaksWhenItStarted() {
        val footer = recordingFooter(recording(), shown = 3)

        assertThat(footer.lead).isEqualTo(TrailWidgetFooter.Lead.Clock(NOW - 1_740_000L))
        assertThat(footer.isPaused).isFalse()
        assertThat(footer.arrival).isNull()
        assertThat(footer.spoken).containsExactly("Started 14:37")
    }

    /** The compact header has room for two chips. Every size shows all three, and none shows one twice. */
    @Test
    fun theBottomLineCarriesTheChipTheHeaderHadNoRoomForAndNoOther() {
        val all = TrailWidgetPolicy.recordingMetrics(recording(), limit = 3).map { it.kind }
        assertThat(all).containsExactly(
            TrailWidgetMetricKind.ASCENT,
            TrailWidgetMetricKind.DISTANCE,
            TrailWidgetMetricKind.AVERAGE_SPEED
        ).inOrder()

        assertThat(recordingFooter(recording(), shown = 2).metric?.kind).isEqualTo(all.last())
        assertThat(recordingFooter(recording(), shown = 3).metric).isNull()
        assertThat(recordingFooter(recording(speedMps = null), shown = 2).metric).isNull()
    }

    @Test
    fun theBottomLineIsSpokenAfterTheStatusAndItsChipAfterTheHeaders() {
        val spokenWalk = TrailWidgetFormatter.trailAccessibilityDescription(
            snapshot = trail(hasFix = true, walk = walk()),
            metrics = emptyList(),
            weather = null,
            units = RegionalUnits(),
            words = words,
            locale = Locale.US,
            footer = footer(trail(hasFix = true, walk = walk()))
        )
        assertThat(spokenWalk).startsWith("Ridge Loop, ")
        assertThat(spokenWalk).endsWith(", 1 hour 30 minutes left, arrive about 16:36")

        val recording = recording()
        val chips = TrailWidgetFormatter.formatMetrics(
            candidates = TrailWidgetPolicy.recordingMetrics(recording, limit = 3),
            unit = DistanceUnit.METRIC,
            words = words,
            locale = Locale.US
        )
        val spokenRecording = TrailWidgetFormatter.recordingAccessibilityDescription(
            snapshot = recording,
            metrics = chips.take(2),
            weather = null,
            units = RegionalUnits(),
            words = words,
            locale = Locale.US,
            footer = recordingFooter(recording, shown = 2)
        )
        assertThat(spokenRecording)
            .endsWith((listOf("Started 14:37") + chips.map { it.accessibilityPhrase }).joinToString(", "))
    }

    private fun footer(snapshot: SharedTrailSnapshot, now: Long = NOW): TrailWidgetFooter? = TrailWidgetFooter.ofTrail(
        snapshot = snapshot,
        nowEpochMillis = now,
        unit = DistanceUnit.METRIC,
        words = words,
        locale = Locale.US,
        zoneId = ZoneOffset.UTC,
        is24Hour = true
    )

    private fun recordingFooter(snapshot: SharedRecordingSnapshot, shown: Int): TrailWidgetFooter =
        TrailWidgetFooter.ofRecording(
            snapshot = snapshot,
            shown = shown,
            unit = DistanceUnit.METRIC,
            words = words,
            locale = Locale.US,
            zoneId = ZoneOffset.UTC,
            is24Hour = true
        )

    private fun walk(
        state: SharedTrailSnapshot.Walk.State = SharedTrailSnapshot.Walk.State.ACTIVE,
        secondsLeft: Double? = 5_400.0,
        metersLeft: Double? = 6_000.0
    ) = SharedTrailSnapshot.Walk(
        state = state,
        coveredFraction = 0.4,
        furthestDistanceMeters = 4_000.0,
        activeSeconds = 3_600.0,
        startedAtEpochMillis = NOW - 3_600_000L,
        secondsLeft = secondsLeft,
        metersLeft = metersLeft
    )

    private fun trail(hasFix: Boolean = false, walk: SharedTrailSnapshot.Walk? = null) = SharedTrailSnapshot(
        hikeId = HikeId("ridge-loop"),
        title = "Ridge Loop",
        tintHex = "#34C759FF",
        totalDistanceMeters = 10_000.0,
        polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
        elevationGainMeters = 620.0,
        liveFix = SharedTrailSnapshot.LiveFix(
            coordinate = GeoCoordinate(47.635, 12.865),
            distanceAlongRouteMeters = 2_500.0,
            offRouteMeters = 5.0,
            timestampEpochMillis = NOW
        ).takeIf { hasFix },
        walk = walk,
        updatedAtEpochMillis = NOW
    )

    private fun recording(speedMps: Double? = 1.2) = SharedRecordingSnapshot(
        sessionId = "recording",
        startedAtEpochMillis = NOW - 1_800_000L,
        distanceMeters = 2_160.0,
        pointCount = 300,
        polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.64, 12.87)),
        elevationGainMeters = 140.0,
        averageSpeedMps = speedMps,
        elapsedSeconds = 1_740.0,
        updatedAtEpochMillis = NOW
    )

    private companion object {
        /** 15:06:40 UTC. */
        const val NOW = 1_750_000_000_000L
    }
}
