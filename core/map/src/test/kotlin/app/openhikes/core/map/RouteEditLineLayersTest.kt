package app.openhikes.core.map

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTrimSpan
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Position

class RouteEditLineLayersTest {
    @Test
    fun aLongerLineTakesNoMoreSourcesOrLayers() {
        val plans = listOf(20_000, 100_000, LONGEST_IMPORT_POINTS).map { points ->
            val line = lineOfRuns(points, stepDegrees = LONG_WALK_DEGREES / points)
            val total = line.totalDistanceMeters
            line.layerPlan(kept = line.keptBetween(total * 0.2, total * 0.9)) to
                line.layerPlan(picked = line.keptBetween(total * 0.2, total * 0.9))
        }

        for ((trimmed, picking) in plans) {
            assertThat(trimmed.sources.keys).isEqualTo(plans.first().first.sources.keys)
            assertThat(trimmed.layerIds()).isEqualTo(plans.first().first.layerIds())
            assertThat(picking.layerIds()).isEqualTo(plans.first().second.layerIds())
            assertThat(trimmed.sources.size).isAtMost(7)
            assertThat(trimmed.layerIds().size).isAtMost(29)
            assertThat(picking.sources.size).isAtMost(7)
            assertThat(picking.layerIds().size).isAtMost(36)
        }
    }

    @Test
    fun aLineOfArrowheadsIsOneLineForEachRunWhereverABlockCouldBeTooShortForOne() {
        val line = lineOfRuns(12_000, 9_000, stepDegrees = LONG_WALK_DEGREES / 21_000)
        val kept = line.keptBetween(700.0, line.totalDistanceMeters - 900.0)
        val plan = line.layerPlan(kept, pattern = RouteLinePattern.ARROWHEADS)

        var zoomsInOneLine = 0
        for (halfZoom in 0..44) {
            val zoom = halfZoom / 2f
            val drawn = plan.under.filter { it.kind == RouteBlockLayerKind.CHEVRONS && zoom in it.zooms }
            val lines = drawn.flatMap { plan.linesOf(it) }
            val lengthDp = line.totalDistanceMeters / MapScaleBarPolicy.metersPerDp(48.0, zoom.toDouble())
            if (lines.size == 2) {
                zoomsInOneLine++
            } else {
                assertWithMessage("dp of line at zoom $zoom").that(lengthDp).isGreaterThan(1_900.0)
                assertThat(drawn.filter { plan.linesOf(it).isNotEmpty() }).hasSize(RouteEditLineCache.MAX_BLOCKS)
            }
        }
        assertThat(zoomsInOneLine).isIn(16..32)
    }

    @Test
    fun aShortStretchOfArrowheadsIsOneLineAtEveryZoomWhereverItLies() {
        val line = lineOfRuns(12_000)
        val seam = line.distances[6_000]

        for ((before, after) in listOf(90.0 to 60.0, 0.0 to 90.0, 90.0 to 0.0)) {
            val kept = line.keptBetween(seam - before, seam + after)
            val plan = line.layerPlan(kept, pattern = RouteLinePattern.ARROWHEADS)
            for (zoom in 0..23) {
                val drawn = plan.under.filter { it.kind == RouteBlockLayerKind.CHEVRONS && zoom.toFloat() in it.zooms }
                assertWithMessage("lines of $before m and $after m at zoom $zoom")
                    .that(drawn.flatMap { plan.linesOf(it) }).hasSize(1)
            }
        }
    }

    @Test
    fun aBlockIsOneSourceThatHoldsAllItIsDrawnAs() {
        val line = lineOfRuns(300, 300)
        val total = line.totalDistanceMeters
        val plan = line.layerPlan(line.keptBetween(90.0, total - 90.0), picked = line.keptBetween(200.0, 700.0))
        val collection = (plan.sources.values.single().data as GeoJsonData.Features).geoJson as FeatureCollection<*, *>

        assertThat(collection.features.map { (it.properties as JsonObject)[ROUTE_EDIT_ROLE_PROPERTY] }).containsExactly(
            JsonPrimitive("CUT"),
            JsonPrimitive("KEPT"),
            JsonPrimitive("PAUSED"),
            JsonPrimitive("PICKED")
        )
        assertThat((plan.under + plan.over).map { it.sourceKey }.toSet()).isEqualTo(plan.sources.keys)
    }

    @Test
    fun aLineOfOnePointOrOfNoneDrawsNothing() {
        for (line in listOf(lineOfRuns(), lineOfRuns(1))) {
            for (kept in listOf(RouteTrimSpan.whole(line), null)) {
                val plan = line.layerPlan(kept, picked = RouteTrimSpan.whole(line))

                assertThat(plan.sources).isEmpty()
                assertThat(plan.layerIds()).isEmpty()
            }
        }
    }

    @Test
    fun aHandleThatCutsTheLastOfABlockChangesNoLayer() {
        val line = lineOfRuns(6_000, 6_000)
        val inSecondBlock = line.keptBetween(line.distances[3_990], line.totalDistanceMeters)
        val pastIt = line.keptBetween(line.distances[4_020], line.totalDistanceMeters)
        val before = line.layerPlan(inSecondBlock)
        val after = line.layerPlan(pastIt)

        assertThat(before.sources.getValue("1").keptLines).isNotEmpty()
        assertThat(after.sources.getValue("1").keptLines).isEmpty()
        assertThat(after.under).isEqualTo(before.under)
        assertThat(line.layerPlan(RouteTrimSpan.whole(line)).under).isEqualTo(before.under)
        assertThat(line.layerPlan(kept = null).under).isEqualTo(before.under)
    }

    @Test
    fun everyKindOfLayerLiesOverTheWholeLineBeforeTheNext() {
        val line = lineOfRuns(3_000, 3_000)
        val total = line.totalDistanceMeters
        val plan = line.layerPlan(line.keptBetween(400.0, total - 400.0))
        val kept = setOf(RouteEditRole.KEPT, RouteEditRole.KEPT_WITHOUT_ARROWS)

        assertThat(plan.under.map { it.kind to it.roles }.distinct()).containsExactly(
            null to setOf(RouteEditRole.CUT),
            RouteBlockLayerKind.BORDER to kept,
            RouteBlockLayerKind.LINE to kept,
            RouteBlockLayerKind.CHEVRONS to setOf(RouteEditRole.KEPT),
            RouteBlockLayerKind.CHEVRONS to setOf(RouteEditRole.ARROWS),
            RouteBlockLayerKind.PAUSED to setOf(RouteEditRole.PAUSED)
        ).inOrder()
        val changes = plan.under.zipWithNext().count { (below, above) -> below.kind != above.kind }
        assertThat(changes).isEqualTo(4)
        assertThat(plan.under.count { it.kind == RouteBlockLayerKind.PAUSED }).isEqualTo(2)
        assertThat(plan.layerIds()).containsNoDuplicates()
        assertThat(plan.over).isEmpty()
        assertThat(line.layerPlan(picked = line.keptBetween(10.0, 90.0)).over.map { it.kind to it.roles }.distinct())
            .containsExactly(null to setOf(RouteEditRole.PICKED))
    }

    private operator fun MapZoomRange.contains(zoom: Float): Boolean = zoom >= min && zoom < max

    private fun RouteEditLineLayerPlan.linesOf(layer: RouteEditLineLayerSpec): List<List<Position>> =
        layer.roles.flatMap { sources.getValue(layer.sourceKey).lines(it) }

    private fun RouteEditLineLayerPlan.layerIds(): List<String> = (under + over).map { it.id }

    private fun RouteProfile.layerPlan(
        kept: RouteTrimSpan? = RouteTrimSpan.whole(this),
        picked: RouteTrimSpan? = null,
        pattern: RouteLinePattern = RouteLinePattern.DIRECTIONAL
    ): RouteEditLineLayerPlan {
        val overlay = MapRouteEditOverlay(
            hikeId = HikeId("edited"),
            tintHex = "#2F7D4F",
            borderHex = "#112233",
            widthDp = 3f,
            linePattern = pattern,
            line = this,
            startHandle = Handle,
            endHandle = Handle
        )
        return routeEditLineLayerPlan(
            geometry = RouteEditLineCache().update(this, kept, picked),
            plan = buildWalkedRouteRenderPlan(overlay.keptRouteStyle(), MapLineOutline.OverLightMap),
            isPicking = picked != null
        )
    }

    private companion object {
        /** As many points as a GPX file may hold. */
        const val LONGEST_IMPORT_POINTS = 500_000
        const val LONG_WALK_DEGREES = 2.0
        val Handle = GeoCoordinate(latitude = 47.0, longitude = 12.0)
    }
}
