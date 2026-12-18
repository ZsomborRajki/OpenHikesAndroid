package app.openhikes.core.common.community

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RouteBoundary
import app.openhikes.core.model.RouteMotion
import app.openhikes.core.model.RouteProvenance
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PublishedHikeDocumentsTest {
    private val now = 1_782_000_000_000L

    @Test
    fun readsTheRouteTheIosAppWritesWithHeightsClocksAndTags() {
        val route = PublishedHikeDocuments.route(
            """
            {"route":[
              {"latitude":47.60,"longitude":13.00,"elevation":800,"timestamp":741484800},
              {"latitude":47.61,"longitude":13.01,"elevation":850,"timestamp":741485400,"motion":"nonPedestrian"},
              {"latitude":47.62,"longitude":13.02,"elevation":900,"provenance":"inferred","boundary":"paused"}
            ],"unknown":true}
            """.trimIndent().toByteArray(),
            now
        )

        assertThat(route).hasSize(3)
        // Seconds since 2001-01-01, as Foundation writes a Date.
        assertThat(route[0].timestampEpochMillis).isEqualTo((741_484_800L + 978_307_200L) * 1_000L)
        assertThat(route[0].elevationMeters).isEqualTo(800.0)
        assertThat(route[1].motion).isEqualTo(RouteMotion.NON_PEDESTRIAN)
        assertThat(route[2].provenance).isEqualTo(RouteProvenance.INFERRED)
        assertThat(route[2].boundary).isEqualTo(RouteBoundary.PAUSED)
        assertThat(route[2].timestampEpochMillis).isNull()
    }

    @Test
    fun aDroppedPointPassesItsPauseToTheNextOneKept() {
        val route = PublishedHikeDocuments.route(
            """
            {"route":[
              {"latitude":47.60,"longitude":13.00},
              {"latitude":47.61,"longitude":13.01},
              {"latitude":95.0,"longitude":13.02,"boundary":"paused"},
              {"latitude":47.63,"longitude":13.03}
            ]}
            """.trimIndent().toByteArray(),
            now
        )

        assertThat(route.map { it.boundary }).containsExactly(null, null, RouteBoundary.PAUSED).inOrder()
    }

    @Test
    fun aPauseOnTheFirstPointIsDropped() {
        val route = PublishedHikeDocuments.route(
            """{"route":[{"latitude":47.6,"longitude":13.0,"boundary":"paused"},{"latitude":47.61,"longitude":13.01}]}"""
                .toByteArray(),
            now
        )

        assertThat(route.first().boundary).isNull()
    }

    @Test
    fun implausibleClocksAndHeightsAreLeftOutNotTheirPoints() {
        val route = PublishedHikeDocuments.route(
            """
            {"route":[
              {"latitude":47.60,"longitude":13.00,"elevation":99999,"timestamp":-500000000},
              {"latitude":47.61,"longitude":13.01,"timestamp":999999999999}
            ]}
            """.trimIndent().toByteArray(),
            now
        )

        assertThat(route).hasSize(2)
        assertThat(route[0].elevationMeters).isNull()
        assertThat(route[0].timestampEpochMillis).isNull()
        assertThat(route[1].timestampEpochMillis).isNull()
    }

    @Test
    fun answersNothingForAnythingThatIsNotARouteWorthDrawing() {
        assertThat(PublishedHikeDocuments.route("not json".toByteArray(), now)).isEmpty()
        assertThat(PublishedHikeDocuments.route("""{"route":[]}""".toByteArray(), now)).isEmpty()
        assertThat(
            PublishedHikeDocuments.route("""{"route":[{"latitude":47.6,"longitude":13.0}]}""".toByteArray(), now)
        )
            .isEmpty()
        assertThat(
            PublishedHikeDocuments.route(
                """{"route":[{"latitude":47.6,"longitude":13.0},{"latitude":47.7,"longitude":13.1},{"latitude":47.8,"longitude":13.2}]}"""
                    .toByteArray(),
                now,
                maximumPoints = 2
            )
        ).isEmpty()
    }

    @Test
    fun readsPhotoPinsInOrderKeepingOnlySpotsOnTheMap() {
        val pins = PublishedHikeDocuments.photoPins(
            """[{"capturedAt":741484800,"latitude":47.6,"longitude":13.0},{"capturedAt":741485400},{"capturedAt":741486000,"latitude":91,"longitude":0}]"""
                .toByteArray()
        )

        assertThat(pins).hasSize(3)
        assertThat(pins[0].coordinate).isEqualTo(GeoCoordinate(47.6, 13.0))
        assertThat(pins[0].capturedAtEpochMillis).isEqualTo((741_484_800L + 978_307_200L) * 1_000L)
        assertThat(pins[1].coordinate).isNull()
        assertThat(pins[2].coordinate).isNull()
        assertThat(PublishedHikeDocuments.photoPins("{}".toByteArray())).isEmpty()
    }

    @Test
    fun decodesTheOutlineAsAFiveDecimalPolyline() {
        // Google's documented example polyline.
        val outline = PublishedHikeDocuments.outline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")

        assertThat(outline).hasSize(3)
        assertThat(outline[0].latitude).isWithin(1e-6).of(38.5)
        assertThat(outline[0].longitude).isWithin(1e-6).of(-120.2)
        assertThat(outline[2].latitude).isWithin(1e-6).of(43.252)
        assertThat(PublishedHikeDocuments.outline(null)).isEmpty()
        assertThat(PublishedHikeDocuments.outline("")).isEmpty()
        assertThat(PublishedHikeDocuments.outline("_p~iF~ps|U")).isEmpty()
    }
}
