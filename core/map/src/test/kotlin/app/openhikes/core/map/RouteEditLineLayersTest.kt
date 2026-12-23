package app.openhikes.core.map

import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapScaleBarPolicy
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.RouteTrimSpan
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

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
            assertThat(trimmed.sources.map { it.key }).isEqualTo(plans.first().first.sources.map { it.key })
            assertThat(trimmed.layerIds()).isEqualTo(plans.first().first.layerIds())
            assertThat(picking.layerIds()).isEqualTo(plans.first().second.layerIds())
            assertThat(trimmed.sources.size).isAtMost(12)
            assertThat(trimmed.layerIds().size).isAtMost(32)
            assertThat(picking.sources.size).isAtMost(18)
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
            val lines = drawn.flatMap { layer -> plan.sources.single { it.key == layer.sourceKey }.part.lines }
            val lengthDp = line.totalDistanceMeters / MapScaleBarPolicy.metersPerDp(48.0, zoom.toDouble())
            if (lines.size == 2) {
                zoomsInOneLine++
            } else {
                assertWithMessage("dp of line at zoom $zoom").that(lengthDp).isGreaterThan(1_900.0)
                assertThat(drawn).hasSize(RouteEditLineCache.MAX_BLOCKS)
            }
        }
        assertThat(zoomsInOneLine).isIn(16..32)
    }

    @Test
    fun everyKindOfLayerLiesOverTheWholeLineBeforeTheNext() {
        val line = lineOfRuns(3_000, 3_000)
        val total = line.totalDistanceMeters
        val plan = line.layerPlan(line.keptBetween(400.0, total - 400.0))

        assertThat(plan.under.map { it.sourceKey.substringBefore('-') to it.kind }.distinct()).containsExactly(
            "cut" to null,
            "kept" to RouteBlockLayerKind.BORDER,
            "kept" to RouteBlockLayerKind.LINE,
            "kept" to RouteBlockLayerKind.CHEVRONS,
            "pauses" to RouteBlockLayerKind.PAUSED
        ).inOrder()
        val changes = plan.under.zipWithNext().count { (below, above) -> below.kind != above.kind }
        assertThat(changes).isEqualTo(4)
        assertThat(plan.layerIds()).containsNoDuplicates()
        assertThat(plan.over).isEmpty()
        assertThat(line.layerPlan(picked = line.keptBetween(10.0, 90.0)).over.map { it.kind }.distinct())
            .containsExactly(null)
    }

    private operator fun MapZoomRange.contains(zoom: Float): Boolean = zoom >= min && zoom < max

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
            startHandle = coordinates.first(),
            endHandle = coordinates.last()
        )
        return routeEditLineLayerPlan(
            geometry = RouteEditLineCache().update(this, kept, picked),
            plan = buildWalkedRouteRenderPlan(overlay.keptRouteStyle(), MapLineOutline.OverLightMap)
        )
    }

    private companion object {
        /** As many points as a GPX file may hold. */
        const val LONGEST_IMPORT_POINTS = 500_000
        const val LONG_WALK_DEGREES = 2.0
    }
}
