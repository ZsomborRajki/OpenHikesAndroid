package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailStatsProfileTest {
    @Test
    fun levelsRunFromTheLowestToTheHighestHeight() {
        val profile = checkNotNull(TrailStatsProfile.of(listOf(600.0, 900.0, 750.0)))

        assertThat(profile.levels).containsExactly(0.0, 1.0, 0.5).inOrder()
        assertThat(profile.runs).containsExactly(0..2)
        assertThat(profile.position).isNull()
    }

    @Test
    fun aGentleRouteIsScaledToTheLeastReliefAndDrawsNearlyLevel() {
        val profile = checkNotNull(TrailStatsProfile.of(listOf(400.0, 410.0, 405.0)))

        assertThat(profile.levels[1]).isWithin(1e-9).of(10.0 / TrailStatsProfile.MINIMUM_RELIEF_METERS)
        assertThat(checkNotNull(TrailStatsProfile.of(listOf(400.0, 400.0))).levels).containsExactly(0.0, 0.0)
    }

    @Test
    fun pausesSplitTheLineIntoRunsAndIndicesThatNameNoHeightArePassedOver() {
        val profile = checkNotNull(
            TrailStatsProfile.of(
                heights = listOf(100.0, 120.0, 140.0, 500.0, 520.0, 540.0),
                pauseIndices = listOf(9, 3, 0, -1, 3)
            )
        )

        assertThat(profile.runs).containsExactly(0..2, 3..5).inOrder()
    }

    @Test
    fun theHikersPlaceIsClampedOntoTheRoute() {
        val heights = listOf(100.0, 200.0)

        assertThat(TrailStatsProfile.of(heights, position = 1.4)?.position).isEqualTo(1.0)
        assertThat(TrailStatsProfile.of(heights, position = -0.2)?.position).isEqualTo(0.0)
        assertThat(TrailStatsProfile.of(heights, position = Double.NaN)?.position).isNull()
    }

    @Test
    fun theMarkStandsOnTheLineBetweenTwoHeights() {
        val profile = checkNotNull(TrailStatsProfile.of(listOf(0.0, 100.0, 50.0)))

        assertThat(profile.levelAt(0.25)).isWithin(1e-9).of(0.5)
        assertThat(profile.levelAt(0.75)).isWithin(1e-9).of(0.75)
        assertThat(profile.levelAt(2.0)).isWithin(1e-9).of(0.5)
    }

    @Test
    fun betweenTwoPiecesTheMarkTakesTheNearerEndRatherThanASlope() {
        val profile = checkNotNull(
            TrailStatsProfile.of(heights = listOf(0.0, 0.0, 100.0, 100.0), pauseIndices = listOf(2))
        )

        // A third of the way is the first piece's end, two thirds the second's start.
        assertThat(profile.levelAt(0.4)).isEqualTo(0.0)
        assertThat(profile.levelAt(0.6)).isEqualTo(1.0)
    }

    @Test
    fun fewerThanTwoHeightsOrOneThatIsNotANumberHasNoShape() {
        assertThat(TrailStatsProfile.of(emptyList())).isNull()
        assertThat(TrailStatsProfile.of(listOf(800.0))).isNull()
        assertThat(TrailStatsProfile.of(listOf(800.0, Double.NaN))).isNull()
    }

    @Test
    fun aTrailSnapshotsProfileCarriesTheLiveFixAsThePosition() {
        val snapshot = SharedTrailSnapshot(
            hikeId = HikeId("ridge"),
            title = "Ridge",
            tintHex = "#34C759FF",
            totalDistanceMeters = 1_000.0,
            polyline = listOf(GeoCoordinate(47.0, 12.0), GeoCoordinate(47.01, 12.0)),
            elevationProfileMeters = listOf(600.0, 800.0),
            elevationProfilePauseIndices = null,
            liveFix = SharedTrailSnapshot.LiveFix(
                coordinate = GeoCoordinate(47.005, 12.0),
                distanceAlongRouteMeters = 250.0,
                offRouteMeters = 2.0,
                timestampEpochMillis = 0L
            ),
            updatedAtEpochMillis = 0L
        )

        assertThat(snapshot.statsProfile?.position).isWithin(1e-9).of(0.25)
        assertThat(snapshot.copy(liveFix = null).statsProfile?.position).isNull()
        assertThat(snapshot.copy(elevationProfileMeters = null).statsProfile).isNull()
    }
}
