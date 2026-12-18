package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

/**
 * Which travel modes Trail Maker offers, and the one place a mode it does not offer becomes one
 * it does: Cycling and Driving are hidden until the routing squares can route them, while a
 * drawing kept in either still reads and opens in Walking.
 */
class TrailTravelModeTest {
    @Test
    fun trailMakerOffersHikingAndWalkingInThatOrder() {
        assertThat(TrailTravelMode.offered).containsExactly(TrailTravelMode.HIKING, TrailTravelMode.WALKING).inOrder()
        assertThat(TrailTravelMode.CYCLING.isOffered).isFalse()
        assertThat(TrailTravelMode.DRIVING.isOffered).isFalse()
    }

    @Test
    fun everyOfferedModeIsOneTheTrailGraphCanRoute() {
        for (mode in TrailTravelMode.entries) {
            assertThat(mode.isOffered).isEqualTo(mode.trailGraphNetwork != null)
        }
    }

    @Test
    fun anOfferedModeStaysItselfAndCyclingAndDrivingAreDrawnInWalking() {
        assertThat(TrailTravelMode.HIKING.offeredMode).isEqualTo(TrailTravelMode.HIKING)
        assertThat(TrailTravelMode.WALKING.offeredMode).isEqualTo(TrailTravelMode.WALKING)
        assertThat(TrailTravelMode.CYCLING.offeredMode).isEqualTo(TrailTravelMode.WALKING)
        assertThat(TrailTravelMode.DRIVING.offeredMode).isEqualTo(TrailTravelMode.WALKING)
        for (mode in TrailTravelMode.entries) assertThat(mode.offeredMode.isOffered).isTrue()
    }

    @Test
    fun aDrawingKeptInAHiddenModeStillReads() {
        val json = Json { ignoreUnknownKeys = true }
        for (hidden in listOf("CYCLING", "DRIVING")) {
            val stored = json.decodeFromString(
                StoredTrailDraft.serializer(),
                """{"waypoints":[{"id":"a","latitude":47.718,"longitude":12.831}],"travelMode":"$hidden"}"""
            )

            assertThat(stored.waypoints.map { it.id }).containsExactly("a")
            assertThat(stored.travelMode).isEqualTo(TrailTravelMode.valueOf(hidden))
        }
    }
}
