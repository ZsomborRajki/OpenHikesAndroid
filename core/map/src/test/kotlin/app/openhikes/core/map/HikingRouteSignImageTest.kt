package app.openhikes.core.map

import app.openhikes.core.common.hikingroutes.OsmcSymbol
import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.model.RouteNetwork
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The image id a hiking-route sign is asked for by, which spells the sign out. */
class HikingRouteSignImageTest {
    @Test
    fun aSignReadsBackFromItsImageIdWhateverItsNumberOrWaymarkHoldsIn() {
        val signs = listOf(
            WaymarkSign(RouteNetwork.INTERNATIONAL, WaymarkSign.Content.Reference("E4")),
            WaymarkSign(RouteNetwork.REGIONAL, WaymarkSign.Content.Reference("SL-LP101")),
            WaymarkSign(RouteNetwork.LOCAL, WaymarkSign.Content.Reference("~1 Ö:~")),
            symbolSign(RouteNetwork.LOCAL, "red:white:red_bar"),
            symbolSign(RouteNetwork.NATIONAL, "blue:white:blue_bar:red_dot:E4:yellow"),
            symbolSign(RouteNetwork.REGIONAL, "green:white::שביל:black"),
            symbolSign(RouteNetwork.LOCAL, "red:white:red_bar:%2F~:black")
        )
        for (sign in signs) assertThat(HikingRouteSignImage.sign(HikingRouteSignImage.id(sign))).isEqualTo(sign)
        assertThat(HikingRouteSignImage.id(signs.first())).isEqualTo("hiking-route-sign:4rE4")
    }

    @Test
    fun twoTagsThatDrawTheSameWaymarkAskForOneImage() {
        assertThat(HikingRouteSignImage.id(symbolSign(RouteNetwork.LOCAL, "red:white:red_bar")))
            .isEqualTo(HikingRouteSignImage.id(symbolSign(RouteNetwork.LOCAL, "blue:white:red_bar:red_hiker")))
    }

    @Test
    fun anIdThatIsNotOneOfTheLayersIsNotDrawn() {
        for (id in listOf(
            "water",
            "hiking-route-sign:",
            "hiking-route-sign:9rE4",
            "hiking-route-sign:0rE4",
            "hiking-route-sign:4xE4",
            "hiking-route-sign:4r",
            "hiking-route-sign:4sred%3Apink",
            "hiking-route-sign:4r%ZZ",
            "hiking-route-sign:4r" + "E".repeat(400),
            "hiking-route-signs:4E4"
        )) {
            assertThat(HikingRouteSignImage.sign(id)).isNull()
        }
    }

    private fun symbolSign(network: RouteNetwork, tag: String) =
        WaymarkSign(network, WaymarkSign.Content.Symbol(OsmcSymbol.parse(tag)!!))
}
