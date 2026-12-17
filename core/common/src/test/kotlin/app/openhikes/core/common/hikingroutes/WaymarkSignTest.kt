package app.openhikes.core.common.hikingroutes

import app.openhikes.core.model.RouteNetwork
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What a route's sign says, and which network frames it (ported from the iOS app's `WaymarkSignTests`). */
class WaymarkSignTest {
    @Test
    fun aRoutesNumberIsItsSignAndARouteWithNoNumberOrNameHasNone() {
        assertThat(WaymarkSign.from(mapOf("network" to "rwn", "ref" to "Arn"))?.text).isEqualTo("Arn")
        assertThat(WaymarkSign.from(mapOf("network" to "lwn", "ref" to "13"))?.text).isEqualTo("13")
        assertThat(WaymarkSign.from(mapOf("network" to "nwn"))).isNull()
        assertThat(WaymarkSign.from(mapOf("network" to "iwn", "ref" to "  "))).isNull()
    }

    @Test
    fun aSignIsFramedByItsRoutesNetworkAndARouteOutsideTheSchemeIsALocalOne() {
        assertThat(WaymarkSign.from(mapOf("network" to "iwn", "ref" to "E4"))?.network)
            .isEqualTo(RouteNetwork.INTERNATIONAL)
        assertThat(WaymarkSign.from(mapOf("ref" to "7"))?.network).isEqualTo(RouteNetwork.LOCAL)
        assertThat(WaymarkSign.from(mapOf("ref" to "7"))).isEqualTo(
            WaymarkSign.from(
                mapOf(
                    "network" to "lwn",
                    "ref" to "7"
                )
            )
        )
        assertThat(WaymarkSign.from(mapOf("network" to "rwn", "ref" to "7")))
            .isNotEqualTo(WaymarkSign.from(mapOf("network" to "lwn", "ref" to "7")))
    }

    @Test
    fun aNumberIsNeverCutOneTooLongToDrawWholeLeavesTheRouteWithoutASign() {
        val twelve = WaymarkSign.from(mapOf("ref" to "PR-LP 12"))
        assertThat(twelve?.text).isEqualTo("PR-LP12")
        assertThat(twelve).isNotEqualTo(WaymarkSign.from(mapOf("ref" to "PR-LP 13")))
        assertThat(WaymarkSign.from(mapOf("ref" to "Zuweg Rheinsteig 12"))).isNull()
    }

    @Test
    fun aRouteWithNoNumberIsCalledByItsNameWholeWhenShortByItsCapitalsOrByItsStart() {
        val cases = listOf(
            mapOf("ref" to "VA A44") to "VAA44",
            mapOf("ref" to "01 A") to "01A",
            mapOf("ref" to "SL-LP 101") to "SL-LP101",
            mapOf("name" to "Arn") to "Arn",
            mapOf("name" to "Salzburger Almenweg") to "SA",
            mapOf("name" to "Tauernhöhenweg 502") to "T502",
            mapOf("name" to "Viehkogelrunde") to "Viehk",
            mapOf("name" to "kleine runde") to "klein"
        )
        for ((tags, expected) in cases) {
            assertThat(WaymarkSign.reference(tags)).isEqualTo(expected)
        }
    }

    @Test
    fun aNameIsCutOnlyBetweenWholeCharacters() {
        assertThat(WaymarkSign.reference(mapOf("name" to "🇫🇷 tour du lac"))).isEqualTo("🇫🇷tour")
    }

    @Test
    fun aRoutesWaymarkIsItsSignAndItsNumberStandsInWhereItHasNone() {
        val symbol = OsmcSymbol.parse("red:white:red_bar")!!
        assertThat(WaymarkSign.from(mapOf("osmc:symbol" to "red:white:red_bar", "ref" to "443"))?.content)
            .isEqualTo(WaymarkSign.Content.Symbol(symbol))
        assertThat(WaymarkSign.from(mapOf("osmc:symbol" to "red:pink_star", "ref" to "443"))?.content)
            .isEqualTo(WaymarkSign.Content.Reference("443"))
        assertThat(WaymarkSign.from(mapOf("osmc:symbol" to "red:" + "x".repeat(500), "ref" to "443"))?.content)
            .isEqualTo(WaymarkSign.Content.Reference("443"))
    }

    @Test
    fun aWaymarksTextIsTheSignsAndARouteWithAWaymarkNeedsNoNumber() {
        val sign = WaymarkSign.from(mapOf("network" to "nwn", "osmc:symbol" to "blue:white:blue_bar:E4:black"))
        assertThat(sign?.text).isEqualTo("E4")
        assertThat(sign?.network).isEqualTo(RouteNetwork.NATIONAL)
        assertThat(WaymarkSign.from(mapOf("osmc:symbol" to "red:white:red_bar"))?.text).isNull()
    }

    @Test
    fun twoRoutesWhoseWaymarksDrawTheSameShareOneSign() {
        val plain = WaymarkSign.from(mapOf("osmc:symbol" to "red:white:red_bar"))
        val otherWayColour = WaymarkSign.from(mapOf("osmc:symbol" to "blue:white:red_bar:"))
        assertThat(otherWayColour).isEqualTo(plain)
    }

    @Test
    fun aNumberPiledWithCombiningMarksIsNoSign() {
        assertThat(WaymarkSign.from(mapOf("ref" to "4" + "\u0336".repeat(20)))).isNull()
        assertThat(WaymarkSign.from(mapOf("ref" to "Ö1"))?.text).isEqualTo("Ö1")
    }

    @Test
    fun aWaymarkWithAMarkTheLayerCannotDrawLeavesTheRouteItsNumber() {
        assertThat(WaymarkSign.from(mapOf("osmc:symbol" to "red:white:red_hiker:red_dot", "ref" to "443"))?.content)
            .isEqualTo(WaymarkSign.Content.Reference("443"))
    }
}
