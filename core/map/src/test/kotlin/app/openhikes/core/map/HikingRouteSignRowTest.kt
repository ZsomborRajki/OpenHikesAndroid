package app.openhikes.core.map

import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.model.RouteNetwork
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The image id a row of hiking-route signs is asked for by, which spells the row out. */
class HikingRouteSignRowTest {
    @Test
    fun aRowReadsBackFromItsImageIdWhateverItsNumbersHoldIn() {
        val row = HikingRouteSignRow(
            listOf(
                WaymarkSign(RouteNetwork.INTERNATIONAL, "E4"),
                WaymarkSign(RouteNetwork.REGIONAL, "SL-LP101"),
                WaymarkSign(RouteNetwork.LOCAL, "~1 Ö")
            )
        )
        assertThat(HikingRouteSignRow.fromImageId(row.imageId)).isEqualTo(row)
        assertThat(row.imageId).startsWith("hiking-route-signs:4E4~")
    }

    @Test
    fun anIdThatIsNotOneOfTheLayersIsNotDrawn() {
        for (id in listOf(
            "water",
            "hiking-route-signs:",
            "hiking-route-signs:9E4",
            "hiking-route-signs:0E4",
            "hiking-route-signs:x"
        )) {
            assertThat(HikingRouteSignRow.fromImageId(id)).isNull()
        }
    }
}
