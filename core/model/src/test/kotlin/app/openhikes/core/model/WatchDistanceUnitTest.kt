package app.openhikes.core.model

import app.openhikes.core.model.DistanceUnit.IMPERIAL
import app.openhikes.core.model.DistanceUnit.METRIC
import app.openhikes.core.model.WatchDistanceUnit.Said
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchDistanceUnitTest {
    private fun reading(
        unit: DistanceUnit,
        at: Long,
        state: WatchPhoneRecordingState = WatchPhoneRecordingState.RECORDING
    ) = WatchPhoneRecording(state = state, distanceUnit = unit, updatedAtEpochMillis = at)

    private fun trail(unit: DistanceUnit, sentAt: Long) = WatchTrail(
        hikeId = "hike-$sentAt",
        title = "Ridge",
        points = listOf(GeoCoordinate(46.0, 8.0), GeoCoordinate(46.01, 8.0)),
        pauseIndices = emptyList(),
        junctions = emptyList(),
        lengthMeters = 1_112.0,
        toleranceMeters = 2.0,
        sentAtEpochMillis = sentAt,
        distanceUnit = unit
    )

    @Test
    fun theSettingsUnitOutranksEveryReadingAndTrailHoweverNew() {
        val unit = WatchDistanceUnit.ofPhone(IMPERIAL, Said(METRIC, 9L), listOf(trail(METRIC, sentAt = 8L)))

        assertThat(unit).isEqualTo(IMPERIAL)
    }

    @Test
    fun withoutOneTheNewestReadingOrTrailStandsIn() {
        assertThat(WatchDistanceUnit.ofPhone(null, Said(IMPERIAL, 2L), listOf(trail(METRIC, sentAt = 1L))))
            .isEqualTo(IMPERIAL)
        assertThat(WatchDistanceUnit.ofPhone(null, Said(IMPERIAL, 2L), listOf(trail(METRIC, sentAt = 3L))))
            .isEqualTo(METRIC)
        val trails = listOf(trail(METRIC, sentAt = 1L), trail(IMPERIAL, sentAt = 4L), trail(METRIC, sentAt = 3L))
        assertThat(WatchDistanceUnit.ofPhone(null, reading = null, trails)).isEqualTo(IMPERIAL)
    }

    /** With nothing recording the phone's reading says metric whatever the phone shows. */
    @Test
    fun anIdleReadingSaysNothingOfTheUnit() {
        val idle = reading(METRIC, at = 9L, state = WatchPhoneRecordingState.IDLE)

        assertThat(WatchDistanceUnit.saidBy(idle)).isNull()
        assertThat(WatchDistanceUnit.saidBy(null)).isNull()
    }

    @Test
    fun aReadingOfAHikeUnderWayNamesTheUnitPausedToo() {
        val paused = reading(IMPERIAL, at = 9L, state = WatchPhoneRecordingState.PAUSED)

        assertThat(WatchDistanceUnit.saidBy(paused)).isEqualTo(Said(IMPERIAL, 9L))
        assertThat(WatchDistanceUnit.saidBy(reading(METRIC, at = 8L))).isEqualTo(Said(METRIC, 8L))
    }

    @Test
    fun aPhoneThatNeverSaidGivesNone() {
        assertThat(WatchDistanceUnit.ofPhone(settings = null, reading = null, trails = emptyList())).isNull()
    }
}
