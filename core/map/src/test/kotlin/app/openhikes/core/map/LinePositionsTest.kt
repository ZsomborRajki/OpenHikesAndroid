package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteShade
import app.openhikes.core.model.RouteShadeStretch
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlin.math.abs
import org.junit.Test
import org.maplibre.spatialk.geojson.Position

/** The lines handed to MapLibre, which joins two points by their numbers and not the short way. */
class LinePositionsTest {
    private val eastward = listOf(179.985, 179.995, -179.995, -179.985).map { GeoCoordinate(-16.8, it) }
    private val bothWays = listOf(eastward, eastward.reversed())

    @Test
    fun aLineAcrossThe180thMeridianRunsOnPastItAndComesBackToWhereItWas() {
        val there = toLinePositions(eastward)
        assertLongitudes(there, 179.985, 179.995, 180.005, 180.015)
        assertLongitudes(toLinePositions(eastward.reversed()), -179.985, -179.995, -180.005, -180.015)

        val andBack = toLinePositions(eastward + eastward.reversed())
        assertThat(andBack.takeLast(2).map { it.longitude }).containsExactly(179.995, 179.985).inOrder()
    }

    @Test
    fun aLineThatNeverCrossesKeepsItsPositionsAsTheyAre() {
        val line = listOf(-180.0, -0.1, 12.825712345678901, 179.99999999999997, 180.0).map { Position(it, 47.7) }

        assertThat(line.takingTheShortWay()).isSameInstanceAs(line)
        assertThat(emptyList<Position>().takingTheShortWay()).isEmpty()
    }

    @Test
    fun recordedAndSavedLinesTakeTheShortWay() {
        bothWays.forEach { line ->
            assertShortSteps(toPositionLines(listOf(line)))
        }
    }

    @Test
    fun communityLinesTakeTheShortWay() {
        bothWays.forEach { line ->
            assertShortSteps(communityLineFeatures(line).features.map { it.geometry.coordinates })
        }
    }

    @Test
    fun aLineThatTouchesThe180thMeridianOrStartsAnewThereStaysOnItsSide() {
        assertLongitudes(toLinePositions(listOf(179.99, -180.0).map { GeoCoordinate(-16.8, it) }), 179.99, 180.0)
        assertLongitudes(toLinePositions(listOf(-179.99, 180.0).map { GeoCoordinate(-16.8, it) }), -179.99, -180.0)

        val (before, after) = toPositionLines(listOf(eastward.take(2), eastward.drop(2)))
        assertLongitudes(before, 179.985, 179.995)
        assertLongitudes(after, -179.995, -179.985)
    }

    @Test
    fun theColorsOfALineTakeTheShortWay() {
        bothWays.forEach { line ->
            for (blended in listOf(true, false)) {
                val features = buildPartitionedShadeFeatures(
                    walkedSegments = listOf(line),
                    shadedStretches = listOf(
                        RouteShadeStretch(RouteShade.EASIEST, line.subList(0, 3), joinsPrevious = false),
                        RouteShadeStretch(RouteShade.HARD, line.subList(2, 4), joinsPrevious = true)
                    ),
                    baseTintHex = "#1B7F3B",
                    blendTransitions = blended
                ).features

                assertShortSteps(features.map { it.geometry.coordinates })
            }
        }
    }

    @Test
    fun anEditedLineTakesTheShortWayAlsoWhereItsHandleStandsInTheStepAcross() {
        bothWays.forEach { line ->
            val profile = RouteProfile.from(line.map { RouteCoordinate(it.latitude, it.longitude) })
            val middle = profile.totalDistanceMeters / 2
            for (offset in listOf(-100.0, 100.0)) {
                val kept = profile.keptBetween(middle + offset, profile.totalDistanceMeters)
                val geometry = RouteEditLineCache(minLegsPerBlock = 2).update(profile, kept, picked = kept)

                (geometry.blocks + listOfNotNull(geometry.overview)).forEach { block ->
                    assertShortSteps(RouteEditRole.entries.flatMap(block::lines))
                }
            }
        }
    }

    private fun assertLongitudes(line: List<Position>, vararg longitudes: Double) {
        assertThat(line).hasSize(longitudes.size)
        line.zip(longitudes.toList()).forEach { (position, longitude) ->
            assertThat(position.longitude).isWithin(1e-9).of(longitude)
        }
    }

    private fun assertShortSteps(lines: List<List<Position>>) {
        assertThat(lines).isNotEmpty()
        lines.forEach { line ->
            line.zipWithNext { from, to ->
                assertWithMessage("$line").that(abs(to.longitude - from.longitude)).isLessThan(0.1)
            }
        }
    }
}
