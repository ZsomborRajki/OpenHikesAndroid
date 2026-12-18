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

        val takenOff = hikeRoute(borderHex = RouteBorder.TRANSPARENT_HEX, pattern = RouteLinePattern.SOLID)
        for (outline in listOf(lightMap, darkMap)) {
            val plan = buildWalkedRouteRenderPlan(takenOff, outline)
            assertThat(plan.borderColor).isNull()
            assertThat(plan.borderWidthDp).isNull()
        }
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

    private companion object {
        val DARK_STYLE_IDS = setOf(MapStyleCatalog.openHikesDark.id, MapStyleCatalog.openHikesTerrainDark.id)
    }
}
