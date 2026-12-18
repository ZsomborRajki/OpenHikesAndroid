package app.openhikes.core.map

import androidx.compose.ui.graphics.Color
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapStyle
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteLinePattern
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class MapLineOutlineTest {
    private val lightMap = outlineOver(MapStyleCatalog.openHikes)
    private val darkMap = outlineOver(MapStyleCatalog.openHikesDark)

    @Test
    fun theOutlineIsBlackOverAMapDrawnLightAndWhiteOverOneDrawnDarkWhicheverThemeThePhoneUses() {
        for (style in MapStyleCatalog.all) {
            val expected = if (style.id in DARK_STYLE_IDS) Color.White else Color.Black
            for (phoneIsDark in listOf(false, true)) {
                assertWithMessage("${style.id}, phone dark=$phoneIsDark")
                    .that(outlineOver(style, phoneIsDark).color)
                    .isEqualTo(expected)
            }
        }
    }

    @Test
    fun theLibrarysLinesAreOutlinedByTheMap() {
        assertThat(buildLibraryLineRenderPlan(libraryLine(), lightMap).borderColor).isEqualTo(Color.Black)

        val overDark = buildLibraryLineRenderPlan(libraryLine(), darkMap)
        assertThat(overDark.borderColor).isEqualTo(Color.White)
        assertThat(overDark.lineColor).isEqualTo(Color(0xFFD85A17))
        assertThat(overDark.opacity).isWithin(1e-6f).of(0.6f)
    }

    @Test
    fun theSharedHikesLinesAreOutlinedByTheMapAndFadedWithIt() {
        for (isPreviewed in listOf(false, true)) {
            val route = communityRoute(isPreviewed)
            val overLight = buildCommunityRouteRenderPlan(route, lightMap, fallbackTint = Color.Green)
            val overDark = buildCommunityRouteRenderPlan(route, darkMap, fallbackTint = Color.Green)
            assertThat(overLight.borderColor).isEqualTo(Color.Black)
            assertThat(overDark.borderColor).isEqualTo(Color.White)
            assertThat(overDark.lineColor).isEqualTo(Color(0xFF1E64B4))
            assertThat(overDark.borderWidth).isGreaterThan(overDark.lineWidth)
            assertThat(overDark.opacity).isEqualTo(overLight.opacity)
        }
        val faded = buildCommunityRouteRenderPlan(communityRoute(isPreviewed = false), darkMap, Color.Green)
        val previewed = buildCommunityRouteRenderPlan(communityRoute(isPreviewed = true), darkMap, Color.Green)
        assertThat(faded.opacity).isLessThan(previewed.opacity)
    }

    @Test
    fun aHikeNobodyPickedABorderForIsOutlinedByTheMapItIsOn() {
        val route = hikeRoute(borderHex = RouteBorder.NONE_HEX, pattern = RouteLinePattern.SOLID)
        assertThat(buildWalkedRouteRenderPlan(route, lightMap).borderColor).isEqualTo(Color.Black)
        assertThat(buildWalkedRouteRenderPlan(route, darkMap).borderColor).isEqualTo(Color.White)

        // An arrowheads line has no stroke: its chevrons carry the border instead.
        val arrowheads = hikeRoute(borderHex = RouteBorder.NONE_HEX, pattern = RouteLinePattern.ARROWHEADS)
        assertThat(buildWalkedRouteRenderPlan(arrowheads, lightMap).chevronSpec?.borderColor).isEqualTo(Color.Black)
        assertThat(buildWalkedRouteRenderPlan(arrowheads, darkMap).chevronSpec?.borderColor).isEqualTo(Color.White)

        // What cannot be read was never a pick: the map decides it too.
        val unreadable = hikeRoute(borderHex = "#12", pattern = RouteLinePattern.SOLID)
        assertThat(buildWalkedRouteRenderPlan(unreadable, darkMap).borderColor).isEqualTo(Color.White)
    }

    @Test
    fun aBorderTheHikerPickedStaysOnEveryMapBlackIncluded() {
        val pickedBlack = hikeRoute(borderHex = RouteBorder.BLACK_HEX, pattern = RouteLinePattern.SOLID)
        assertThat(buildWalkedRouteRenderPlan(pickedBlack, lightMap).borderColor).isEqualTo(Color.Black)
        assertThat(buildWalkedRouteRenderPlan(pickedBlack, darkMap).borderColor).isEqualTo(Color.Black)

        val pickedWhite = hikeRoute(borderHex = RouteBorder.WHITE_HEX, pattern = RouteLinePattern.DASHED)
        assertThat(buildWalkedRouteRenderPlan(pickedWhite, lightMap).borderColor).isEqualTo(Color.White)
        assertThat(buildWalkedRouteRenderPlan(pickedWhite, darkMap).borderColor).isEqualTo(Color.White)

        val pickedCharcoal = hikeRoute(borderHex = RouteBorder.CHARCOAL_HEX, pattern = RouteLinePattern.DIRECTIONAL)
        assertThat(buildWalkedRouteRenderPlan(pickedCharcoal, darkMap).borderColor).isEqualTo(Color(0xFF2B302C))

        // A backup may carry a picked border as #RRGGBB, which is opaque whatever its last digits.
        val restoredBlack = hikeRoute(borderHex = "#000000", pattern = RouteLinePattern.SOLID)
        assertThat(buildWalkedRouteRenderPlan(restoredBlack, darkMap).borderColor).isEqualTo(Color.Black)
        val restoredYellow = hikeRoute(borderHex = "#FFFF00", pattern = RouteLinePattern.SOLID)
        assertThat(buildWalkedRouteRenderPlan(restoredYellow, lightMap).borderColor).isEqualTo(Color(0xFFFFFF00))

        val takenOff = hikeRoute(borderHex = RouteBorder.TRANSPARENT_HEX, pattern = RouteLinePattern.SOLID)
        for (outline in listOf(lightMap, darkMap)) {
            val plan = buildWalkedRouteRenderPlan(takenOff, outline)
            assertThat(plan.borderColor).isNull()
            assertThat(plan.borderWidthDp).isNull()
        }
    }

    @Test
    fun aWalksCoveredStretchesStandClearOfTheLineAndItsOutlineOnEveryMap() {
        for (outline in listOf(lightMap, darkMap)) {
            for (widthDp in listOf(1f, 3f, 4.5f, 12f)) {
                val route = hikeRoute(RouteBorder.NONE_HEX, RouteLinePattern.SOLID).copy(widthDp = widthDp)
                val line = buildWalkedRouteRenderPlan(route, outline)
                val coverage = WalkCoverageRenderPlan.over(walkCoverage(), listOf(route))
                val message = "width $widthDp over a map drawn dark=${outline.mapIsDark}"
                // Its white casing is wider than the outline, white over a dark map included, and
                // the stretch itself wider than the line: walked reads apart from not walked.
                val outlineWidthDp = requireNotNull(line.borderWidthDp)
                assertWithMessage(message).that(coverage.casingWidthDp).isGreaterThan(outlineWidthDp)
                assertWithMessage(message).that(coverage.lineWidthDp).isGreaterThan(line.lineWidthDp)
                assertWithMessage(message).that(coverage.lineColor).isEqualTo(Color(0xFF1B7F3B))
            }
        }
        // A hike not on the map is sized as a selected default-width line.
        val alone = WalkCoverageRenderPlan.over(walkCoverage(), routes = emptyList())
        assertThat(alone.lineWidthDp).isWithin(1e-4f).of(4.5f * 1.6f)
        assertThat(alone.casingWidthDp).isWithin(1e-4f).of(4.5f * 2.6f)
    }

    @Test
    fun aLegStillBeingRoutedOrComeBackStraightIsOutlinedInPhaseWithItsDashes() {
        val leg = listOf(GeoCoordinate(47.7, 12.8), GeoCoordinate(47.71, 12.81))
        val buckets = TrailDraftLineBuckets(
            alternatives = emptyList(),
            solid = listOf(leg),
            routing = listOf(leg),
            degraded = listOf(leg)
        )
        for ((outline, color) in listOf(lightMap to Color.Black, darkMap to Color.White)) {
            val casings = buildTrailDraftCasingPlans(buckets, outline).associateBy { it.id }
            assertThat(casings.keys).containsExactly(
                "trail-draft-casing",
                "trail-draft-routing-casing",
                "trail-draft-degraded-casing"
            )
            assertThat(casings.values.map { it.color }.toSet()).containsExactly(color)
            assertThat(casings.getValue("trail-draft-casing").dashPattern).isNull()
            for ((id, legDashes) in listOf(
                "trail-draft-routing-casing" to TRAIL_DRAFT_ROUTING_DASHES,
                "trail-draft-degraded-casing" to TRAIL_DRAFT_DEGRADED_DASHES
            )) {
                val casing = casings.getValue(id)
                // MapLibre measures dashes in widths of their own line: the same lengths on the ground.
                val casingDp = requireNotNull(casing.dashPattern).map { it * casing.widthDp }
                val legDp = legDashes.map { it * TRAIL_DRAFT_LEG_STROKE_WIDTH_DP }
                assertWithMessage(id).that(casingDp.size).isEqualTo(legDp.size)
                casingDp.zip(legDp).forEach { (casingLength, legLength) ->
                    assertWithMessage(id).that(casingLength).isWithin(1e-9).of(legLength)
                }
            }
            // The ticks of a leg being routed keep open gaps through their outline.
            val routingGapDp = TRAIL_DRAFT_ROUTING_DASHES[1] * TRAIL_DRAFT_LEG_STROKE_WIDTH_DP
            assertThat(routingGapDp).isGreaterThan(TRAIL_DRAFT_LEG_BORDER_WIDTH_DP.toDouble())
        }
        val settledBuckets = buckets.copy(routing = emptyList(), degraded = emptyList())
        val settledOnly = buildTrailDraftCasingPlans(settledBuckets, darkMap)
        assertThat(settledOnly.map { it.id }).containsExactly("trail-draft-casing")
    }

    @Test
    fun thePullCoverHidesTheKeptLineAndItsOutlineOnEveryMap() {
        for (outline in listOf(lightMap, darkMap)) {
            for (pattern in RouteLinePattern.entries) {
                for (borderHex in listOf(RouteBorder.NONE_HEX, RouteBorder.WHITE_HEX, RouteBorder.TRANSPARENT_HEX)) {
                    val edit = routeEdit(widthDp = 3f, borderHex = borderHex, pattern = pattern)
                    val kept = buildWalkedRouteRenderPlan(
                        hikeRoute(borderHex, pattern).copy(widthDp = 3f),
                        outline
                    )
                    val drawnExtentDp = listOfNotNull(
                        kept.lineWidthDp,
                        kept.borderWidthDp,
                        kept.chevronSpec?.let { it.halfWidthDp * 2f + (it.borderStrokeWidthDp ?: it.strokeWidthDp) }
                    ).max()
                    assertWithMessage("$pattern, border '$borderHex', map drawn dark=${outline.mapIsDark}")
                        .that(routeEditPullCoverWidthDp(edit, outline))
                        .isGreaterThan(drawnExtentDp)
                }
            }
        }
        // A line with no outline keeps the cover it had: the line and a margin each side.
        val bare = routeEdit(widthDp = 3f, borderHex = RouteBorder.TRANSPARENT_HEX, pattern = RouteLinePattern.SOLID)
        assertThat(routeEditPullCoverWidthDp(bare, darkMap)).isWithin(1e-4f).of(6f)
    }

    private fun outlineOver(style: MapStyle, phoneIsDark: Boolean = false): MapLineOutline =
        MapLineOutline.over(mapBackdropFor(style).chrome.resolveDarkTheme(systemDarkTheme = phoneIsDark))

    private fun libraryLine() = MapLibraryLineOverlay(
        hikeId = HikeId("h-lib"),
        tintHex = "#D85A17",
        runs = listOf(listOf(GeoCoordinate(47.7, 12.8), GeoCoordinate(47.71, 12.81)))
    )

    private fun communityRoute(isPreviewed: Boolean) = MapCommunityRouteItem(
        listingId = "listing-1",
        coordinates = listOf(GeoCoordinate(47.7, 12.8), GeoCoordinate(47.71, 12.81)),
        tintHex = "#1E64B4",
        isPreviewed = isPreviewed
    )

    private fun hikeRoute(borderHex: String, pattern: RouteLinePattern) = MapRouteOverlay(
        hikeId = HikeId("h1"),
        walkedSegments = listOf(listOf(GeoCoordinate(47.7, 12.8), GeoCoordinate(47.71, 12.81))),
        pausedSegments = emptyList(),
        tintHex = "#1B7F3B",
        borderHex = borderHex,
        widthDp = 4f,
        linePattern = pattern,
        isSelected = true
    )

    private fun walkCoverage() = MapWalkCoverageOverlay(
        hikeId = HikeId("h1"),
        segments = listOf(listOf(GeoCoordinate(47.7, 12.8), GeoCoordinate(47.705, 12.805))),
        tintHex = "#1B7F3B"
    )

    private fun routeEdit(widthDp: Float, borderHex: String, pattern: RouteLinePattern) = MapRouteEditOverlay(
        hikeId = HikeId("h1"),
        tintHex = "#1B7F3B",
        borderHex = borderHex,
        widthDp = widthDp,
        linePattern = pattern,
        keptWalkedSegments = listOf(listOf(GeoCoordinate(47.7, 12.8), GeoCoordinate(47.71, 12.81))),
        pullCoverSegments = listOf(listOf(GeoCoordinate(47.7, 12.8), GeoCoordinate(47.705, 12.805))),
        startHandle = GeoCoordinate(47.7, 12.8),
        endHandle = GeoCoordinate(47.71, 12.81)
    )

    private companion object {
        val DARK_STYLE_IDS = setOf(
            MapStyleCatalog.openHikesDark.id,
            MapStyleCatalog.openHikesTerrainDark.id,
            // Satellite imagery is dark at every hour.
            MapStyleCatalog.stadiaSatellite.id
        )
    }
}
