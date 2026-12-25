package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WatchFollowReadingTest {
    private fun reading(isOnTrail: Boolean?, hasReachedEnd: Boolean = false) = WatchFollowReading(
        isOnTrail = isOnTrail,
        coveredFraction = 0.25,
        metersLeft = 1_500.0,
        nextJunction = null,
        hasReachedEnd = hasReachedEnd
    )

    @Test
    fun aStalePositionSaysNeitherOnNorOffTheTrail() {
        assertThat(reading(isOnTrail = true).status(isPositionStale = false)).isEqualTo(WatchFollowStatus.ON_TRAIL)
        assertThat(reading(isOnTrail = false).status(isPositionStale = false)).isEqualTo(WatchFollowStatus.OFF_TRAIL)

        for (isOnTrail in listOf(true, false)) {
            assertThat(reading(isOnTrail).status(isPositionStale = true)).isEqualTo(WatchFollowStatus.FINDING_LOCATION)
        }
    }

    @Test
    fun beforeTheFirstPositionTheHikerIsBeingFound() {
        assertThat(reading(isOnTrail = null).status(isPositionStale = false))
            .isEqualTo(WatchFollowStatus.FINDING_LOCATION)
    }

    /** No fix is asked for after the end, so the last position only gets older. */
    @Test
    fun aFinishedTrailIsNotALostLocation() {
        val finished = reading(isOnTrail = true, hasReachedEnd = true)

        assertThat(finished.status(isPositionStale = false)).isEqualTo(WatchFollowStatus.REACHED_END)
        assertThat(finished.status(isPositionStale = true)).isEqualTo(WatchFollowStatus.REACHED_END)
    }
}
