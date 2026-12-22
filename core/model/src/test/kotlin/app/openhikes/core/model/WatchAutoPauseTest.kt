package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchAutoPauseTest {
    private val startMillis = 1_767_225_600_000L
    private val autoPause = WatchAutoPause()

    private fun at(second: Long): Long = startMillis + second * 1_000L

    private fun fix(second: Long, metersNorth: Double) = LocationFix(
        latitude = 47.0 + metersNorth / METERS_PER_DEGREE_LATITUDE,
        longitude = 19.0,
        timestampEpochMillis = at(second),
        horizontalAccuracyMeters = 5.0
    )

    private fun observe(second: Long, metersNorth: Double): Long? =
        autoPause.observe(fix(second, metersNorth), nowEpochMillis = at(second))

    private fun hold(second: Long, metersNorth: Double): WatchAutoPause.Departure? =
        autoPause.hold(fix(second, metersNorth), receivedAtEpochMillis = at(second))

    /** Stands within a few meters of the start until the rule calls it a stop, at second 300. */
    private fun stop() {
        for (second in 0L until 300L step 5L) assertThat(observe(second, (second % 3) * 2.0)).isNull()
        assertThat(observe(300, 1.0)).isEqualTo(at(0))
    }

    @Test
    fun fiveMinutesInOnePlaceIsAStopSinceTheHikerCameThere() = stop()

    @Test
    fun aSlowWalkIsNeverAStop() {
        for (second in 0L..1_200L step 5L) assertThat(observe(second, second * 0.3)).isNull()
    }

    @Test
    fun aStopWhereGpsGoesQuietIsCalledAtTheDecisionTime() {
        listOf(0L, 10L, 20L, 35L).forEach { observe(it, 1.0) }
        assertThat(autoPause.decisionEpochMillis).isEqualTo(at(300))

        assertThat(autoPause.tick(at(299))).isNull()
        assertThat(autoPause.tick(at(300))).isEqualTo(at(0))
    }

    @Test
    fun aSilenceThatBeganOnTheMoveIsNoStop() {
        observe(0, 0.0)
        observe(10, 14.0)

        assertThat(autoPause.tick(at(400))).isNull()
    }

    @Test
    fun aFixAlreadyOldWhenItCameSaysNothing() {
        observe(0, 0.0)

        assertThat(autoPause.observe(fix(300, 0.0), nowEpochMillis = at(340))).isNull()
        assertThat(observe(345, 0.0)).isEqualTo(at(0))
    }

    @Test
    fun walkingOnGivesBackTheGroundSinceTheFirstStepAway() {
        stop()
        listOf(305L, 310L, 315L).forEach { assertThat(hold(it, 2.0)).isNull() }

        val departure = (0L..7L).firstNotNullOf { step -> hold(320 + step * 5, 8.0 + step * 7.0) }

        // The last fix in place is the first of the way out: the next is farther from the stop.
        assertThat(departure.sinceEpochMillis).isEqualTo(at(315))
        assertThat(departure.walkedAway.map { it.fix.timestampEpochMillis })
            .containsExactlyElementsIn((315L..340L step 5L).map(::at)).inOrder()
        assertThat(departure.walkedAway.map { it.receivedAtEpochMillis })
            .isEqualTo(departure.walkedAway.map { it.fix.timestampEpochMillis })
    }

    @Test
    fun aDepartureIsAnsweredUntilItIsTakenAndMovesUpOnceNoMoreGroundCanBeHeld() {
        stop()
        val first = (0L..10L).firstNotNullOf { step -> hold(305 + step * 5, 5.0 + step * 7.0) }
        val calledAt = first.walkedAway.last().fix.timestampEpochMillis
        assertThat(first.sinceEpochMillis).isEqualTo(at(305))

        val next = autoPause.hold(fix((calledAt - startMillis) / 1_000L + 5, 60.0), calledAt + 5_000L)
        assertThat(next?.sinceEpochMillis).isEqualTo(first.sinceEpochMillis)
        assertThat(next?.walkedAway).hasSize(first.walkedAway.size + 1)

        var last = checkNotNull(next)
        repeat(AutoPauseWatch.MAXIMUM_HELD_FIXES) { count ->
            last = checkNotNull(hold(400 + count * 5L, 70.0 + count * 7.0))
        }
        assertThat(last.walkedAway).hasSize(AutoPauseWatch.MAXIMUM_HELD_FIXES)
        assertThat(last.sinceEpochMillis).isEqualTo(last.walkedAway.first().fix.timestampEpochMillis)

        autoPause.reset()
        assertThat(hold(2_000, 1_000.0)).isNull()
    }

    private companion object {
        const val METERS_PER_DEGREE_LATITUDE = 111_195.0
    }
}
