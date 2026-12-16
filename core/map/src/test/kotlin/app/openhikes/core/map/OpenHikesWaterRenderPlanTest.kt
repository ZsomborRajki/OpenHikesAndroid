package app.openhikes.core.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesWaterRenderPlanTest {
    @Test
    fun riverAppearsFromZoom8AndStreamsFromZoom12() {
        assertThat(OpenHikesWaterRenderPlan.minZoomFor("river")).isEqualTo(8)
        for (kind in listOf("stream", "canal", "ditch", "drain")) {
            assertThat(OpenHikesWaterRenderPlan.minZoomFor(kind)).isEqualTo(12)
        }
        assertThat(OpenHikesWaterRenderPlan.minZoomFor("lake")).isNull()

        assertThat(OpenHikesWaterRenderPlan.widthDp("river", 7)).isNull()
        assertThat(OpenHikesWaterRenderPlan.widthDp("river", 8)).isWithin(TOL).of(0.7f)
        assertThat(OpenHikesWaterRenderPlan.widthDp("river", 14)).isWithin(TOL).of(4.5f)
        assertThat(OpenHikesWaterRenderPlan.widthDp("river", 18)).isWithin(TOL).of(12.0f)
        assertThat(OpenHikesWaterRenderPlan.widthDp("river", 21)).isWithin(TOL).of(12.0f)

        assertThat(OpenHikesWaterRenderPlan.widthDp("stream", 11)).isNull()
        assertThat(OpenHikesWaterRenderPlan.widthDp("stream", 12)).isWithin(TOL).of(0.8f)
        assertThat(OpenHikesWaterRenderPlan.widthDp("stream", 14)).isWithin(TOL).of(2.0f)
        assertThat(OpenHikesWaterRenderPlan.widthDp("stream", 18)).isWithin(TOL).of(4.0f)

        assertThat(OpenHikesWaterRenderPlan.widthDp("canal", 14)).isWithin(TOL).of(2.0f * 1.4f)
        assertThat(OpenHikesWaterRenderPlan.widthDp("ditch", 15)).isWithin(TOL).of(2.0f)
        assertThat(OpenHikesWaterRenderPlan.widthDp("drain", 17)).isWithin(TOL).of(3.0f)
    }

    @Test
    fun glowsCoverMinorWaterwaysBetweenZoom13And17AndNeverRivers() {
        for (z in 8..18) {
            assertThat(OpenHikesWaterRenderPlan.glowSpec("river", z)).isNull()
        }

        assertThat(OpenHikesWaterRenderPlan.glowSpec("stream", 12)).isNull()
        assertThat(OpenHikesWaterRenderPlan.glowSpec("stream", 18)).isNull()

        val z13 = OpenHikesWaterRenderPlan.glowSpec("stream", 13)!!
        assertThat(z13.alpha).isWithin(TOL).of(0.70f)
        assertThat(z13.widthDp).isWithin(TOL).of(2.0f)
        assertThat(z13.includeCulverts).isTrue()

        val z14 = OpenHikesWaterRenderPlan.glowSpec("stream", 14)!!
        assertThat(z14.alpha).isWithin(TOL).of(0.85f)
        assertThat(z14.widthDp).isWithin(TOL).of(2.6f)
        assertThat(z14.includeCulverts).isFalse()

        assertThat(OpenHikesWaterRenderPlan.glowSpec("canal", 14)!!.alpha).isWithin(TOL).of(0.85f)
        assertThat(OpenHikesWaterRenderPlan.glowSpec("canal", 15)).isNull()
    }

    @Test
    fun intermittentDashesMatchShallowAndDeepCartoIntervals() {
        val riverShallow = OpenHikesWaterRenderPlan.intermittentDash("river", 10)!!
        assertThat(riverShallow.dashDp).isWithin(TOL).of(8f)
        assertThat(riverShallow.gapDp).isWithin(TOL).of(4f)
        assertThat(riverShallow.dashArrayInWidths[0]).isWithin(TOL).of(8f / 1.5f)
        assertThat(riverShallow.dashArrayInWidths[1]).isWithin(TOL).of(4f / 1.5f)

        val streamZ14 = OpenHikesWaterRenderPlan.intermittentDash("stream", 14)!!
        assertThat(streamZ14.dashDp).isWithin(TOL).of(4f)
        assertThat(streamZ14.gapDp).isWithin(TOL).of(3f)
        assertThat(streamZ14.dashArrayInWidths[0]).isWithin(TOL).of(2.0f)
        assertThat(streamZ14.dashArrayInWidths[1]).isWithin(TOL).of(1.5f)
    }

    @Test
    fun culvertsApplyTunnelGeometryFromThresholdAndFallBackToOpenWaterBelow() {
        assertThat(OpenHikesWaterRenderPlan.culvertSpec("river", 11)).isNull()
        val riverZ12 = OpenHikesWaterRenderPlan.culvertSpec("river", 12)!!
        assertThat(riverZ12.outerWidthDp).isWithin(TOL).of(2.3f)
        assertThat(riverZ12.innerWidthDp).isWithin(TOL).of(0.8f)

        assertThat(OpenHikesWaterRenderPlan.culvertSpec("stream", 13)).isNull()
        val streamZ14 = OpenHikesWaterRenderPlan.culvertSpec("stream", 14)!!
        assertThat(streamZ14.outerWidthDp).isWithin(TOL).of(3.0f)
        assertThat(streamZ14.innerWidthDp).isWithin(TOL).of(1.5f)

        val streamZ15 = OpenHikesWaterRenderPlan.culvertSpec("stream", 15)!!
        assertThat(streamZ15.outerWidthDp).isWithin(TOL).of(4.0f)
        assertThat(streamZ15.innerWidthDp).isWithin(TOL).of(1.5f)

        val streamSolid = OpenHikesWaterRenderPlan.solidBands.filter { "stream" in it.kinds }
        assertThat(streamSolid.filter { it.spec.includeCulverts }.map { it.zoom }).containsExactly(12, 13).inOrder()
        assertThat(streamSolid.filter { !it.spec.includeCulverts }.map { it.zoom })
            .containsExactly(14, 15, 16, 17, 18).inOrder()
        assertThat(streamSolid.last().isTopOpenEnded).isTrue()
    }

    private companion object {
        const val TOL = 0.001f
    }
}
