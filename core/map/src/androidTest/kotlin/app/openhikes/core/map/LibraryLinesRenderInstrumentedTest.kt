package app.openhikes.core.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteTint
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.BackgroundLayer
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position

/**
 * The library as MapLibre's own renderer draws it from its one source: on the same layers however
 * many hikes it holds, each hike in its color, the newest on top, and nothing over a pause. The
 * pictures are of seeded lines on a white ground, and ask for nothing over the network.
 */
@RunWith(AndroidJUnit4::class)
class LibraryLinesRenderInstrumentedTest {
    @Test
    fun aLibraryOfThreeHundredHikesIsDrawnOnAsManyLayersAsOneHike() {
        val one = draw(listOf(eastWest("only", RED)))
        val many = draw(
            List(300) { index ->
                val north = CENTER.latitude + (index - 150) * 0.0001
                hike("hike-$index", RouteTint.forIndex(index), listOf(at(-SPAN, north), at(SPAN, north)))
            }
        )

        assertThat(many.layerIds).isEqualTo(one.layerIds)
        assertThat(many.layerIds).containsExactly(GROUND_LAYER, "library-line-border", "library-line-stroke").inOrder()
        assertThat(many.sourceCount).isEqualTo(one.sourceCount)
    }

    @Test
    fun eachHikeIsDrawnInItsOwnColor() {
        val image = draw(
            listOf(
                hike("north", RED, listOf(at(-SPAN, NORTH), at(SPAN, NORTH))),
                hike("south", BLUE, listOf(at(-SPAN, SOUTH), at(SPAN, SOUTH)))
            )
        ).image

        val column = (0 until image.height).map { image[image.width / 2, it] }
        assertWithMessage("the northern hike's red").that(column.take(image.height / 2).any { it.isRed() }).isTrue()
        assertWithMessage("no blue in the north").that(column.take(image.height / 2).any { it.isBlue() }).isFalse()
        assertWithMessage("the southern hike's blue").that(column.drop(image.height / 2).any { it.isBlue() }).isTrue()
        assertWithMessage("no red in the south").that(column.drop(image.height / 2).any { it.isRed() }).isFalse()
    }

    @Test
    fun theNewestHikeLiesOnTopWhereTwoCross() {
        // The library lists its newest hike first.
        val newestAcross = draw(listOf(eastWest("new", RED), northSouth("old", BLUE))).image
        assertThat(newestAcross.middle().isRed()).isTrue()

        val newestUpright = draw(listOf(northSouth("new", BLUE), eastWest("old", RED))).image
        assertThat(newestUpright.middle().isBlue()).isTrue()
    }

    @Test
    fun nothingIsDrawnOverAPause() {
        val paused = hike(
            "paused",
            RED,
            listOf(at(-SPAN, CENTER.latitude), at(-GAP, CENTER.latitude)),
            listOf(at(GAP, CENTER.latitude), at(SPAN, CENTER.latitude))
        )
        val image = draw(listOf(paused)).image

        assertWithMessage("the ground between the runs").that(image.middle()).isEqualTo(Color.White)
        val row = (0 until image.width).map { image[it, image.height / 2] }
        assertWithMessage("the run before the pause").that(row.first().isRed()).isTrue()
        assertWithMessage("the run after the pause").that(row.last().isRed()).isTrue()
    }

    private class Drawn(val image: PixelMap, val layerIds: List<String>, val sourceCount: Int)

    private fun draw(libraryLines: List<MapLibraryLineOverlay>): Drawn = runBlocking(Dispatchers.Main) {
        val collection = LibraryLineCollection.Empty.updatedTo(libraryLines)
        val snapshotter = DefaultMapRuntime.instance.createSnapshotter(BaseStyle.Empty) {
            BackgroundLayer(id = GROUND_LAYER, color = const(Color.White))
            LibraryLineLayers(collection = collection, outline = MapLineOutline.OverLightMap)
        }
        try {
            val image = snapshotter.capture(DpSize(SIZE, SIZE)) {
                cameraPosition = CameraPosition(
                    center = Position(longitude = CENTER.longitude, latitude = CENTER.latitude),
                    zoom = ZOOM
                )
                density = Density(DENSITY)
            }.toPixelMap()
            Drawn(image, snapshotter.style.layers.map { it.id }, snapshotter.style.sources.count())
        } finally {
            snapshotter.close()
        }
    }

    private fun PixelMap.middle(): Color = this[width / 2, height / 2]

    private fun Color.isRed(): Boolean = red > blue + INK

    private fun Color.isBlue(): Boolean = blue > red + INK

    private fun hike(id: String, tintHex: String, vararg runs: List<GeoCoordinate>) =
        MapLibraryLineOverlay(HikeId(id), tintHex, runs.toList())

    private fun eastWest(id: String, tintHex: String) =
        hike(id, tintHex, listOf(at(-SPAN, CENTER.latitude), at(SPAN, CENTER.latitude)))

    private fun northSouth(id: String, tintHex: String) = hike(
        id,
        tintHex,
        listOf(at(0.0, CENTER.latitude - SPAN), at(0.0, CENTER.latitude + SPAN))
    )

    private fun at(eastOfCenter: Double, latitude: Double) = GeoCoordinate(latitude, CENTER.longitude + eastOfCenter)

    private companion object {
        const val GROUND_LAYER = "ground"
        const val RED = "#E00000"
        const val BLUE = "#0000E0"
        const val ZOOM = 14.0
        const val DENSITY = 2f
        const val INK = 0.2f

        /** Degrees well past the picture's edge, and a pause well inside it. */
        const val SPAN = 0.05
        const val GAP = 0.0008
        val SIZE = 64.dp
        val CENTER = GeoCoordinate(47.6, 12.95)
        val NORTH = CENTER.latitude + 0.0006
        val SOUTH = CENTER.latitude - 0.0006
    }
}
